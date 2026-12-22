import type {
  QaAssistantMessage,
  QaCitationView,
  QaDeltaEventData,
  QaMessage,
  QaPartKind,
  QaQueryTokenUsage,
  QaSessionSnapshot,
  QaStreamEvent,
  QaTerminalEventData,
} from "./types";

export type SseFrame = {
  id: string | null;
  event: string;
  data: string;
};

/**
 * Incremental SSE frame parser. It tolerates arbitrary chunk boundaries, CRLF/LF/CR line endings,
 * comments (heartbeats) and multi-line data fields without buffering the whole stream.
 */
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
    if (this.line.length > 0) {
      this.finishLine(frames);
    }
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
    if (field === "event") {
      this.eventType = value;
    } else if (field === "data") {
      this.data.push(value);
    } else if (field === "id" && !value.includes("\u0000")) {
      this.eventId = value;
    }
  }

  private dispatch(frames: SseFrame[]) {
    if (this.data.length === 0 && this.eventType === "") {
      this.eventId = null;
      return;
    }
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
  };
  return {
    snapshot: normalized,
    watermark: normalized.throughSeq,
    lastEventId: normalized.throughSeq === "0" ? null : normalized.throughSeq,
    answerNotices: {},
  };
}

/**
 * Applies an HTTP snapshot unless the live stream has already moved past it. The returned state keeps
 * the higher watermark so late HTTP responses cannot roll back newer SSE deltas.
 */
export function applyHttpSnapshot(
  current: QaConversationState | null,
  incoming: QaSessionSnapshot,
): { state: QaConversationState; applied: boolean } {
  if (current === null) {
    return { state: initialConversation(incoming), applied: true };
  }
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
  const next = {
    ...current,
    snapshot: {
      ...incoming,
      throughSeq: normalizeSeq(incoming.throughSeq),
      historyRevision: normalizeSeq(incoming.historyRevision),
    },
    watermark: normalizeSeq(incoming.throughSeq),
    lastEventId:
      seq(incoming.throughSeq) > 0n ? normalizeSeq(incoming.throughSeq) : current.lastEventId,
  };
  return { state: next, applied: true };
}

type SnapshotEventPayload = {
  answerVersionId?: string;
  basisChanged?: boolean;
  addedVersionIds?: string[];
  removedVersionIds?: string[];
  sourceSummaries?: QaCitationView[];
};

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

function applySnapshotEvent(current: QaConversationState, event: QaStreamEvent): Applied {
  if (!isSnapshot(event.data)) return { state: current, result: { effect: "continue" } };
  const applied = applyHttpSnapshot(current, event.data);
  if (!applied.applied) return continueEffect(current);
  const eventSeq = event.id === null ? seq(event.data.throughSeq) : seq(event.id);
  const currentSeq = seq(applied.state.watermark);
  const watermark = eventSeq > currentSeq ? eventSeq.toString() : applied.state.watermark;
  return advance(current, { ...applied.state.snapshot, throughSeq: watermark }, watermark);
}

type EventHandler = (
  current: QaConversationState,
  event: QaStreamEvent,
  watermark: string,
) => Applied;

function pathChanged(
  current: QaConversationState,
  event: QaStreamEvent,
  watermark: string,
): Applied {
  if (!isSnapshot(event.data)) return reconnectFrom(current);
  const snapshotSeq = seq(event.data.throughSeq);
  const finalWatermark = snapshotSeq > BigInt(watermark) ? snapshotSeq.toString() : watermark;
  return {
    state: {
      ...current,
      snapshot: {
        ...event.data,
        throughSeq: finalWatermark,
        historyRevision: normalizeSeq(event.data.historyRevision),
      },
      watermark: finalWatermark,
      lastEventId: finalWatermark,
    },
    result: { effect: "continue" },
  };
}

function delta(current: QaConversationState, event: QaStreamEvent, watermark: string): Applied {
  if (!isDelta(event.data)) return reconnectFrom(current);
  const data = event.data;
  const messages = updateAssistant(current.snapshot.messages, data.answerVersionId, (message) => {
    const parts = [...message.parts];
    const index = parts.findIndex((part) => part.partId === data.partId);
    if (index >= 0) {
      const existing = parts[index]!;
      parts[index] = {
        ...existing,
        markdown: `${existing.markdown}${data.markdownAppend}`,
        citationIds: [...new Set([...existing.citationIds, ...data.citationIds])],
      };
    } else {
      parts.push({
        partId: data.partId,
        kind: data.kind,
        markdown: data.markdownAppend,
        citationIds: [...new Set(data.citationIds)],
      });
    }
    return {
      ...message,
      status: message.status === "QUEUED" ? "RUNNING" : message.status,
      parts,
    };
  });
  if (messages === null) return reconnectFrom(current);
  return advance(current, { ...current.snapshot, messages }, watermark);
}

function sources(current: QaConversationState, event: QaStreamEvent, watermark: string): Applied {
  if (!isSources(event.data)) return reconnectFrom(current);
  const sourceSummaries = event.data.sourceSummaries
    ? replaceAnswerCitations(
        current.snapshot.sourceSummaries,
        event.data.answerVersionId,
        event.data.sourceSummaries,
      )
    : current.snapshot.sourceSummaries;
  return advance(current, { ...current.snapshot, sourceSummaries }, watermark);
}

function terminal(current: QaConversationState, event: QaStreamEvent, watermark: string): Applied {
  if (!isTerminal(event.data)) return reconnectFrom(current);
  const data = event.data;
  const messages = updateAssistant(current.snapshot.messages, data.answerVersionId, (message) => ({
    ...message,
    status: data.state,
    endedAt: new Date().toISOString(),
    ...(data.queryTokenUsage ? { queryTokenUsage: data.queryTokenUsage } : {}),
    ...(data.state === "FAILED" && data.code ? { failureCode: data.code } : {}),
    ...(data.state === "COMPLETED" ? { failureCode: undefined } : {}),
  }));
  if (messages === null) return reconnectFrom(current);
  const sourceSummaries = data.finalCitations
    ? replaceAnswerCitations(
        current.snapshot.sourceSummaries,
        data.answerVersionId,
        data.finalCitations,
      )
    : current.snapshot.sourceSummaries;
  const answerNotices = {
    ...current.answerNotices,
    [data.answerVersionId]: { message: data.message, retryable: data.retryable },
  };
  const snapshot: QaSessionSnapshot = {
    ...current.snapshot,
    messages,
    sourceSummaries,
    historyRevision: data.historyRevision
      ? normalizeSeq(data.historyRevision)
      : current.snapshot.historyRevision,
    contextUsage: data.contextUsage ?? current.snapshot.contextUsage,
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
  const messages = updateAssistant(current.snapshot.messages, data.answerVersionId, (message) => ({
    ...message,
    queryTokenUsage: data.queryTokenUsage,
  }));
  if (messages === null) return reconnectFrom(current);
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

function reconnectFrom(current: QaConversationState): Applied {
  return { state: current, result: { effect: "reconnect" } };
}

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
  return typeof candidate.sessionId === "string" && Array.isArray(candidate.messages);
}

function isDelta(value: unknown): value is QaDeltaEventData {
  if (typeof value !== "object" || value === null) return false;
  const candidate = value as Partial<QaDeltaEventData>;
  return (
    typeof candidate.answerVersionId === "string" &&
    typeof candidate.partId === "string" &&
    typeof candidate.kind === "string" &&
    typeof candidate.markdownAppend === "string" &&
    Array.isArray(candidate.citationIds)
  );
}

function isSources(value: unknown): value is SnapshotEventPayload & { answerVersionId: string } {
  if (typeof value !== "object" || value === null) return false;
  return typeof (value as SnapshotEventPayload).answerVersionId === "string";
}

function isTerminal(value: unknown): value is QaTerminalEventData {
  if (typeof value !== "object" || value === null) return false;
  const candidate = value as Partial<QaTerminalEventData>;
  return (
    typeof candidate.answerVersionId === "string" &&
    (candidate.state === "COMPLETED" || candidate.state === "FAILED")
  );
}

function isUsageUpdate(
  value: unknown,
): value is { answerVersionId: string; queryTokenUsage: QaQueryTokenUsage } {
  if (typeof value !== "object" || value === null) return false;
  const candidate = value as {
    answerVersionId?: unknown;
    queryTokenUsage?: unknown;
  };
  return (
    typeof candidate.answerVersionId === "string" &&
    typeof candidate.queryTokenUsage === "object" &&
    candidate.queryTokenUsage !== null
  );
}

export function parseEventData<T>(event: QaStreamEvent): T | null {
  try {
    return event.data as T;
  } catch {
    return null;
  }
}

export function partKindLabel(kind: QaPartKind): string {
  switch (kind) {
    case "REASONING_SUMMARY":
      return "思考摘要";
    case "MATERIAL":
      return "资料";
    case "NOTICE":
      return "提示";
    default:
      return "通用";
  }
}
