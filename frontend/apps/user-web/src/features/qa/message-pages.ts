import type { QaConversationState } from "./stream";
import type { QaSessionSnapshot } from "./types";

export function previousAnswer(snapshot: QaSessionSnapshot | null) {
  const first = snapshot?.messages[0];
  return first?.role === "USER" ? first.parentMessageId : null;
}

// An older page supplies message-local data only. Live metadata and the SSE watermark
// always belong to the newest page, even when an older HTTP request finishes later.
function prepend(
  prefix: QaSessionSnapshot,
  count: number,
  latest: QaSessionSnapshot,
): QaSessionSnapshot {
  const messages = prefix.messages.slice(0, count);
  const ids = new Set(messages.map((message) => message.messageId));
  return {
    ...latest,
    messages: [...messages, ...latest.messages],
    sourceSummaries: [
      ...prefix.sourceSummaries.filter((item) => ids.has(item.answerVersionId)),
      ...latest.sourceSummaries,
    ],
    siblings: [...prefix.siblings.filter((item) => ids.has(item.messageId)), ...latest.siblings],
  };
}

export function prependHistory(current: QaSessionSnapshot, page: QaSessionSnapshot) {
  const cursor = previousAnswer(current);
  if (
    !cursor ||
    page.sessionId !== current.sessionId ||
    page.historyRevision !== current.historyRevision ||
    page.tailAnswerVersionId !== cursor ||
    page.messages.at(-1)?.messageId !== cursor ||
    page.messages.length % 2 !== 0
  )
    return null;
  const seen = new Set(current.messages.map((message) => message.messageId));
  let parent = previousAnswer(page);
  for (const [index, message] of page.messages.entries()) {
    if (
      message.role !== (index % 2 === 0 ? "USER" : "ASSISTANT") ||
      message.parentMessageId !== parent ||
      seen.has(message.messageId)
    )
      return null;
    seen.add(message.messageId);
    parent = message.messageId;
  }
  const next = previousAnswer(page);
  if (next && seen.has(next)) return null;
  return prepend(page, page.messages.length, current);
}

export function retainHistory(current: QaSessionSnapshot, incoming: QaSessionSnapshot) {
  const cursor = previousAnswer(incoming);
  if (
    !cursor ||
    current.sessionId !== incoming.sessionId ||
    incoming.messages.at(-1)?.messageId !== incoming.tailAnswerVersionId
  )
    return incoming;
  const boundary = current.messages.findIndex((item) => item.messageId === cursor);
  if (boundary < 0) return incoming;
  // A different branch or a deletion can invalidate navigation on previous pages.
  const sameRevision = current.historyRevision === incoming.historyRevision;
  const appended =
    incoming.messages.some((item) => item.messageId === current.tailAnswerVersionId) &&
    incoming.tailAnswerVersionId !== current.tailAnswerVersionId;
  const completed =
    current.activeGeneration !== null &&
    incoming.activeGeneration === null &&
    current.tailAnswerVersionId === incoming.tailAnswerVersionId &&
    BigInt(incoming.historyRevision) === BigInt(current.historyRevision) + 1n;
  return sameRevision || appended || completed
    ? prepend(current, boundary + 1, incoming)
    : incoming;
}

// A page can be ahead of the live stream. Remember only its answers, never
// promote the session cursor: intervening events for other messages must run.
function pageUsageReads(live: QaConversationState, page: QaSessionSnapshot) {
  const sequence = BigInt(page.throughSeq);
  const watermark = BigInt(live.watermark);
  if (sequence <= watermark) return live.usageReadThrough;
  const reads = new Map([...live.usageReadThrough].filter(([, value]) => value > watermark));
  for (const message of page.messages) {
    if (message.role === "ASSISTANT") reads.set(message.messageId, sequence);
  }
  return reads;
}

// Retry only the requested page when a usage update overtook its read. A busy or
// stale server cannot trigger an unbounded loop. Ordinary token deltas never retry.
export async function readHistoryPage(
  read: () => Promise<QaSessionSnapshot>,
  current: () => QaConversationState | null,
  update: (state: QaConversationState) => void,
) {
  for (let attempt = 0; attempt < 2; attempt++) {
    const page = await read();
    const live = current();
    if (!live) return;
    if (BigInt(page.throughSeq) < BigInt(live.historyFloor)) continue;
    const snapshot = prependHistory(live.snapshot, page);
    if (!snapshot) break;
    update({ ...live, snapshot, usageReadThrough: pageUsageReads(live, page) });
    return;
  }
  throw new Error("Stale history page");
}
