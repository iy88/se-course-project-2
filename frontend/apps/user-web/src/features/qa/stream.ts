import { retainHistory } from "#qa-message-pages";
import type {
  QaAssistantMessage,
  QaCitationView,
  QaDeltaEventData,
  QaMessage,
  QaQueryTokenUsage,
  QaSessionSnapshot,
  QaSourcesEventData,
  QaStreamEvent,
  QaTerminalEventData,
} from "./types";

export type SseFrame = {
  id: string | null;
  event: string;
  data: string;
};

/** Incremental SSE parser tolerant of arbitrary chunk boundaries and line endings. */
export class SseParser {
  private line = "";
  private eventType = "";
  private eventId: string | null = null;
  private data: string[] = [];
  private pendingCarriageReturn = false;

  feed(chunk: string): SseFrame[] {
    const frames: SseFrame[] = [];
    for (const character of chunk) {
      if (this.pendingCarriageReturn) {
        this.pendingCarriageReturn = false;
        if (character === "\n") continue;
      }
      if (character === "\r") {
        this.finishLine(frames);
        this.pendingCarriageReturn = true;
      } else if (character === "\n") {
        this.finishLine(frames);
      } else {
        this.line += character;
      }
    }
    return frames;
  }

  end(): SseFrame[] {
    const frames: SseFrame[] = [];
    if (this.line.length > 0) this.finishLine(frames);
    this.dispatch(frames);
    return frames;
  }

  private finishLine(frames: SseFrame[]) {
    const current = this.line;
    this.line = "";
    if (current === "") {
      this.dispatch(frames);
      return;
    }
    if (current.startsWith(":")) return;
    const separator = current.indexOf(":");
    const field = separator < 0 ? current : current.slice(0, separator);
    let value = separator < 0 ? "" : current.slice(separator + 1);
    if (value.startsWith(" ")) value = value.slice(1);
    if (field === "event") this.eventType = value;
    else if (field === "data") this.data.push(value);
    else if (field === "id" && !value.includes("\u0000")) this.eventId = value;
  }

  private dispatch(frames: SseFrame[]) {
    if (this.data.length > 0) {
      frames.push({
        id: this.eventId,
        event: this.eventType === "" ? "message" : this.eventType,
        data: this.data.join("\n"),
      });
    }
    this.eventType = "";
    this.eventId = null;
    this.data = [];
  }
}

export type QaStreamDecision = "continue" | "reconnect" | "stop";

export type QaConversationState = {
  snapshot: QaSessionSnapshot;
  watermark: string;
  // Older pages read before a missed event or unloaded usage update are unsafe to prepend.
  historyFloor: string;
  usageReadThrough: ReadonlyMap<string, bigint>;
  lastEventId: string | null;
  answerNotices: Record<string, { message?: string; retryable?: boolean }>;
};

export type QaEventEffect =
  | { effect: "continue" }
  | { effect: "reconnect" }
  | { effect: "stop" }
  | { effect: "deleted" };

export function normalizeSeq(value: string | null | undefined): string {
  if (value === null || value === undefined || !/^[0-9]+$/u.test(value)) return "0";
  return BigInt(value).toString();
}

function seq(value: string | null | undefined): bigint {
  return BigInt(normalizeSeq(value));
}

export function initialConversation(snapshot: QaSessionSnapshot): QaConversationState {
  const normalized = {
    ...snapshot,
    throughSeq: normalizeSeq(snapshot.throughSeq),
    historyRevision: normalizeSeq(snapshot.historyRevision),
    messages: snapshot.messages.map((message) =>
      message.role === "ASSISTANT"
        ? {
            ...message,
            thinking: message.thinking ?? null,
            content: typeof message.content === "string" ? message.content : "",
          }
        : message,
    ),
  };
  return {
    snapshot: normalized,
    watermark: normalized.throughSeq,
    historyFloor: normalized.throughSeq,
    usageReadThrough: new Map(),
    lastEventId: normalized.throughSeq === "0" ? null : normalized.throughSeq,
    answerNotices: {},
  };
}

function replacePage(current: QaConversationState, page: QaSessionSnapshot, continuous: boolean) {
  const snapshot = continuous ? retainHistory(current.snapshot, page) : page;
  const usageReadThrough = new Map<string, bigint>();
  if (snapshot !== page && current.usageReadThrough.size) {
    const watermark = seq(page.throughSeq);
    for (const message of snapshot.messages) {
      const read = current.usageReadThrough.get(message.messageId);
      if (read !== undefined && read > watermark) usageReadThrough.set(message.messageId, read);
    }
  }
  return { snapshot, usageReadThrough };
}

/** Applies an HTTP snapshot unless an already applied stream moved past it. */
export function applyHttpSnapshot(
  current: QaConversationState | null,
  incoming: QaSessionSnapshot,
): { state: QaConversationState; applied: boolean } {
  if (current === null) return { state: initialConversation(incoming), applied: true };
  const incomingSeq = seq(incoming.throughSeq);
  const currentSeq = seq(current.watermark);
  const incomingRevision = seq(incoming.historyRevision);
  const currentRevision = seq(current.snapshot.historyRevision);
  if (
    incomingSeq < currentSeq ||
    (incomingSeq === currentSeq && incomingRevision < currentRevision)
  ) {
    return { state: current, applied: false };
  }
  const normalizedIncoming = initialConversation(incoming);
  const next: QaConversationState = {
    ...current,
    // A jump can hide usage changes anywhere in the prefix. Refetch it lazily on scroll.
    ...replacePage(current, normalizedIncoming.snapshot, incomingSeq === currentSeq),
    historyFloor: incomingSeq > currentSeq ? normalizedIncoming.watermark : current.historyFloor,
    watermark: normalizedIncoming.watermark,
    lastEventId:
      normalizedIncoming.watermark !== "0" ? normalizedIncoming.watermark : current.lastEventId,
  };
  return { state: next, applied: true };
}

function updateAssistant(
  messages: readonly QaMessage[],
  answerVersionId: string,
  updater: (message: QaAssistantMessage) => QaAssistantMessage,
): QaMessage[] | null {
  let found = false;
  const next = messages.map((message) => {
    if (message.role !== "ASSISTANT" || message.messageId !== answerVersionId) return message;
    found = true;
    return updater(message);
  });
  return found ? next : null;
}

function replaceAnswerCitations(
  current: readonly QaCitationView[],
  answerVersionId: string,
  incoming: readonly QaCitationView[],
): QaCitationView[] {
  const kept = current.filter((citation) => citation.answerVersionId !== answerVersionId);
  const replacements = new Map<string, QaCitationView>();
  for (const citation of incoming) {
    if (citation && typeof citation.citationId === "string") {
      replacements.set(citation.citationId, citation);
    }
  }
  return [...kept, ...replacements.values()];
}

type Applied = { state: QaConversationState; result: QaEventEffect };

function continueEffect(state: QaConversationState): Applied {
  return { state, result: { effect: "continue" } };
}

function advance(
  current: QaConversationState,
  snapshot: QaSessionSnapshot,
  watermark: string,
  answerNotices = current.answerNotices,
): Applied {
  return {
    state: {
      ...current,
      snapshot: { ...snapshot, throughSeq: watermark },
      watermark,
      lastEventId: watermark,
      answerNotices,
    },
    result: { effect: "continue" },
  };
}

function reconnectFrom(current: QaConversationState): Applied {
  return { state: current, result: { effect: "reconnect" } };
}

function applySnapshotEvent(current: QaConversationState, event: QaStreamEvent): Applied {
  if (!isSnapshot(event.data)) return reconnectFrom(current);
  if (seq(event.id) > seq(event.data.throughSeq)) return reconnectFrom(current);
  const applied = applyHttpSnapshot(current, event.data);
  if (!applied.applied) return continueEffect(current);
  const notices = filterNotices(applied.state.answerNotices, applied.state.snapshot.messages);
  return advance(applied.state, applied.state.snapshot, applied.state.watermark, notices);
}

function filterNotices(
  notices: QaConversationState["answerNotices"],
  messages: readonly QaMessage[],
): QaConversationState["answerNotices"] {
  const ids = new Set(messages.map((message) => message.messageId));
  return Object.fromEntries(Object.entries(notices).filter(([id]) => ids.has(id)));
}

function pathChanged(
  current: QaConversationState,
  event: QaStreamEvent,
  watermark: string,
): Applied {
  if (!isSnapshot(event.data)) return reconnectFrom(current);
  const snapshotSeq = seq(event.data.throughSeq);
  const finalWatermark = snapshotSeq > BigInt(watermark) ? snapshotSeq.toString() : watermark;
  const normalized = initialConversation({ ...event.data, throughSeq: finalWatermark });
  return {
    state: {
      ...current,
      ...replacePage(current, normalized.snapshot, finalWatermark === watermark),
      historyFloor: finalWatermark,
      watermark: finalWatermark,
      lastEventId: finalWatermark,
      answerNotices: filterNotices(current.answerNotices, normalized.snapshot.messages),
    },
    result: { effect: "continue" },
  };
}

function delta(current: QaConversationState, event: QaStreamEvent, watermark: string): Applied {
  if (!isDelta(event.data)) return reconnectFrom(current);
  const data = event.data;
  const messages = updateAssistant(current.snapshot.messages, data.answerVersionId, (message) => ({
    ...message,
    status: message.status === "QUEUED" ? "RUNNING" : message.status,
    thinking:
      data.channel === "THINKING"
        ? `${message.thinking ?? ""}${data.textAppend}`
        : message.thinking,
    content: data.channel === "CONTENT" ? `${message.content}${data.textAppend}` : message.content,
  }));
  if (messages === null) return reconnectFrom(current);
  return advance(current, { ...current.snapshot, messages }, watermark);
}

function sources(current: QaConversationState, event: QaStreamEvent, watermark: string): Applied {
  if (!isSources(event.data)) return reconnectFrom(current);
  const data = event.data;
  const messages = updateAssistant(current.snapshot.messages, data.answerVersionId, (message) => ({
    ...message,
    hasCourseEvidence: data.hasCourseEvidence,
  }));
  if (messages === null) return reconnectFrom(current);
  const sourceSummaries = replaceAnswerCitations(
    current.snapshot.sourceSummaries,
    data.answerVersionId,
    data.sourceSummaries,
  );
  return advance(current, { ...current.snapshot, messages, sourceSummaries }, watermark);
}

function terminal(current: QaConversationState, event: QaStreamEvent, watermark: string): Applied {
  if (!isTerminal(event.data)) return reconnectFrom(current);
  const data = event.data;
  const messages = updateAssistant(current.snapshot.messages, data.answerVersionId, (message) => ({
    ...message,
    status: data.state,
    endedAt: new Date().toISOString(),
    queryTokenUsage: data.queryTokenUsage ?? {
      inputStatus: "UNKNOWN",
      outputStatus: "UNKNOWN",
      cacheHitStatus: "UNKNOWN",
      inputTokens: null,
      outputTokens: null,
      cacheHitInputTokens: null,
    },
    ...(data.state === "FAILED" && data.code ? { failureCode: data.code } : {}),
    ...(data.state === "COMPLETED" ? { failureCode: undefined } : {}),
  }));
  if (messages === null) return reconnectFrom(current);
  const answerNotices = {
    ...current.answerNotices,
    [data.answerVersionId]: { message: data.message, retryable: data.retryable },
  };
  const snapshot: QaSessionSnapshot = {
    ...current.snapshot,
    messages,
    historyRevision: data.historyRevision
      ? normalizeSeq(data.historyRevision)
      : current.snapshot.historyRevision,
    contextUsage:
      current.snapshot.tailAnswerVersionId !== data.answerVersionId
        ? current.snapshot.contextUsage
        : data.state === "COMPLETED" && data.contextUsage?.countKind === "EXACT"
          ? data.contextUsage
          : {
              countKind: "UNAVAILABLE",
              usedInputTokens: null,
              contextLimitTokens: null,
              effectiveInputLimitTokens: null,
              remainingInputTokens: null,
              maxOutputTokens: null,
            },
    activeGeneration:
      current.snapshot.activeGeneration?.answerVersionId === data.answerVersionId
        ? null
        : current.snapshot.activeGeneration,
  };
  return advance(current, snapshot, watermark, answerNotices);
}

function usage(current: QaConversationState, event: QaStreamEvent, watermark: string): Applied {
  if (!isUsageUpdate(event.data)) return reconnectFrom(current);
  const data = event.data;
  const read = current.usageReadThrough.get(data.answerVersionId);
  if (read !== undefined && BigInt(watermark) <= read)
    return advance(current, current.snapshot, watermark);
  const messages = updateAssistant(current.snapshot.messages, data.answerVersionId, (message) => ({
    ...message,
    queryTokenUsage: data.queryTokenUsage,
  }));
  if (messages === null)
    return advance({ ...current, historyFloor: watermark }, current.snapshot, watermark);
  return advance(current, { ...current.snapshot, messages }, watermark);
}

const EVENT_HANDLERS: Record<string, EventHandler> = {
  path_changed: pathChanged,
  delta,
  sources,
  completed: terminal,
  failed: terminal,
  query_usage_updated: usage,
};

type EventHandler = (
  current: QaConversationState,
  event: QaStreamEvent,
  watermark: string,
) => Applied;

export function applyStreamEvent(current: QaConversationState, event: QaStreamEvent): Applied {
  if (event.event === "subscription_closed") return { state: current, result: { effect: "stop" } };
  if (event.event === "session_deleted") return { state: current, result: { effect: "deleted" } };
  if (event.event === "snapshot") return applySnapshotEvent(current, event);
  if (event.id === null || !/^[0-9]+$/u.test(event.id)) return continueEffect(current);
  const id = BigInt(event.id);
  const watermark = BigInt(current.watermark);
  if (id <= watermark) return continueEffect(current);
  if (id > watermark + 1n) return reconnectFrom(current);
  const nextWatermark = id.toString();
  const handler = EVENT_HANDLERS[event.event];
  if (!handler) return advance(current, current.snapshot, nextWatermark);
  return handler(current, event, nextWatermark);
}

function isSnapshot(value: unknown): value is QaSessionSnapshot {
  if (typeof value !== "object" || value === null) return false;
  const candidate = value as Partial<QaSessionSnapshot>;
  return (
    typeof candidate.sessionId === "string" &&
    Array.isArray(candidate.messages) &&
    Array.isArray(candidate.sourceSummaries)
  );
}

function isCitation(value: unknown): value is QaCitationView {
  if (typeof value !== "object" || value === null) return false;
  const candidate = value as Partial<QaCitationView>;
  return (
    typeof candidate.citationId === "string" &&
    typeof candidate.answerVersionId === "string" &&
    typeof candidate.ordinal === "number"
  );
}

function isDelta(value: unknown): value is QaDeltaEventData {
  if (typeof value !== "object" || value === null) return false;
  const keys = Object.keys(value);
  if (
    keys.length !== 3 ||
    !keys.every((key) => key === "answerVersionId" || key === "channel" || key === "textAppend")
  ) {
    return false;
  }
  const candidate = value as Partial<QaDeltaEventData>;
  return (
    typeof candidate.answerVersionId === "string" &&
    (candidate.channel === "THINKING" || candidate.channel === "CONTENT") &&
    typeof candidate.textAppend === "string" &&
    candidate.textAppend.length > 0
  );
}

function isSources(value: unknown): value is QaSourcesEventData {
  if (typeof value !== "object" || value === null) return false;
  const candidate = value as Partial<QaSourcesEventData>;
  return (
    typeof candidate.answerVersionId === "string" &&
    (candidate.hasCourseEvidence === undefined ||
      typeof candidate.hasCourseEvidence === "boolean") &&
    typeof candidate.basisChanged === "boolean" &&
    Array.isArray(candidate.addedVersionIds) &&
    candidate.addedVersionIds.every((item) => typeof item === "string") &&
    Array.isArray(candidate.removedVersionIds) &&
    candidate.removedVersionIds.every((item) => typeof item === "string") &&
    Array.isArray(candidate.sourceSummaries) &&
    candidate.sourceSummaries.every(isCitation)
  );
}

function isTerminal(value: unknown): value is QaTerminalEventData {
  if (typeof value !== "object" || value === null) return false;
  const candidate = value as Partial<QaTerminalEventData>;
  return (
    typeof candidate.answerVersionId === "string" &&
    (candidate.state === "COMPLETED" || candidate.state === "FAILED") &&
    typeof candidate.historyRevision === "string" &&
    Array.isArray(candidate.finalCitations) &&
    candidate.finalCitations.every(isCitation)
  );
}

function isUsageUpdate(
  value: unknown,
): value is { answerVersionId: string; queryTokenUsage: QaQueryTokenUsage } {
  if (typeof value !== "object" || value === null) return false;
  const candidate = value as { answerVersionId?: unknown; queryTokenUsage?: unknown };
  return (
    typeof candidate.answerVersionId === "string" &&
    typeof candidate.queryTokenUsage === "object" &&
    candidate.queryTokenUsage !== null
  );
}
