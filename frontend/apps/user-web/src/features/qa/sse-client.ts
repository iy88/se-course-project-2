import { SseParser, type QaStreamDecision, type SseFrame } from "./stream";
import type { QaSseStatus, QaStreamEvent } from "./types";
import { markQaPerformance } from "./telemetry";

export type QaStreamHandlers = {
  onStatus?: (status: QaSseStatus) => void;
  onEvent?: (
    event: QaStreamEvent,
    generation: number,
    signal: AbortSignal,
  ) => QaStreamDecision | Promise<QaStreamDecision> | void;
  onUnauthorized?: () => void;
  onAccessLost?: (message: string) => void;
  onDeleted?: () => void;
  onError?: (message: string) => void;
};

export type QaStreamHandle = {
  close: () => void;
  reconnect: () => void;
  generation: () => number;
};

type StreamContext = {
  sessionId: string;
  handlers: QaStreamHandlers;
  closed: boolean;
  generation: number;
  attempt: number;
  lastEventId: string | null;
  controller: AbortController | null;
  timer: number | null;
};

const baseDelayMs = 600;
const maxDelayMs = 10_000;

function retryDelay(attempt: number): number {
  const exponential = Math.min(maxDelayMs, baseDelayMs * 2 ** Math.min(attempt, 5));
  return Math.round(exponential * (0.75 + Math.random() * 0.5));
}

function parseRetryAfter(value: string | null): number | null {
  if (value === null) return null;
  const trimmed = value.trim();
  if (!/^[0-9]+$/u.test(trimmed)) return null;
  const seconds = Number(trimmed);
  return Number.isSafeInteger(seconds) && seconds >= 0 ? seconds * 1000 : null;
}

export function connectQaStream(
  sessionId: string,
  initialLastEventId: string | null,
  handlers: QaStreamHandlers,
): QaStreamHandle {
  const context: StreamContext = {
    sessionId,
    handlers,
    closed: false,
    generation: 0,
    attempt: 0,
    lastEventId: initialLastEventId,
    controller: null,
    timer: null,
  };
  void runConnection(context);
  return {
    close: () => closeStream(context),
    reconnect: () => reconnectNow(context),
    generation: () => context.generation,
  };
}

function clearTimer(context: StreamContext) {
  if (context.timer !== null) {
    window.clearTimeout(context.timer);
    context.timer = null;
  }
}

function closeStream(context: StreamContext) {
  context.closed = true;
  clearTimer(context);
  context.controller?.abort();
  context.controller = null;
  context.handlers.onStatus?.("closed");
}

function scheduleReconnect(context: StreamContext, delayMs: number) {
  if (context.closed) return;
  clearTimer(context);
  context.handlers.onStatus?.("reconnecting");
  const expectedGeneration = context.generation;
  context.timer = window.setTimeout(() => {
    context.timer = null;
    if (!context.closed && expectedGeneration === context.generation) {
      void runConnection(context);
    }
  }, delayMs);
}

function reconnectNow(context: StreamContext) {
  if (context.closed) return;
  context.controller?.abort();
  clearTimer(context);
  context.attempt = 0;
  void runConnection(context);
}

async function runConnection(context: StreamContext) {
  if (context.closed) return;
  context.generation += 1;
  if (context.generation > 1) markQaPerformance("reconnect-start");
  const generation = context.generation;
  context.controller?.abort();
  const controller = new AbortController();
  context.controller = controller;
  if (context.attempt === 0) context.handlers.onStatus?.("connecting");
  try {
    await openStream(context, controller, generation);
  } catch (failure) {
    handleConnectionFailure(context, failure, controller.signal, generation);
  }
}

function handleConnectionFailure(
  context: StreamContext,
  failure: unknown,
  signal: AbortSignal,
  generation: number,
) {
  if (context.closed || generation !== context.generation || signal.aborted) return;
  context.handlers.onError?.(failure instanceof Error ? failure.message : "SSE_CONNECTION_FAILED");
  scheduleReconnect(context, retryDelay(context.attempt));
  context.attempt = Math.min(context.attempt + 1, 5);
}

async function openStream(context: StreamContext, controller: AbortController, generation: number) {
  const headers: Record<string, string> = {
    Accept: "text/event-stream",
    "X-QA-Stream-Mode": "incremental",
  };
  if (context.lastEventId !== null) headers["Last-Event-ID"] = context.lastEventId;
  const response = await fetch(
    `/api/v1/qa/sessions/${encodeURIComponent(context.sessionId)}/events`,
    {
      method: "GET",
      credentials: "include",
      cache: "no-store",
      headers,
      signal: controller.signal,
    },
  );
  if (context.closed || generation !== context.generation) return;
  const action = handleResponse(context, response);
  if (action !== "read" || response.body === null) {
    await response.body?.cancel().catch(() => undefined);
    return;
  }
  context.attempt = 0;
  context.handlers.onStatus?.("open");
  await readResponse(context, response.body, generation, controller.signal);
  if (context.closed || generation !== context.generation) return;
  scheduleReconnect(context, retryDelay(context.attempt));
  context.attempt = Math.min(context.attempt + 1, 5);
}

function handleResponse(context: StreamContext, response: Response): "read" | "retry" | "stop" {
  const status = response.status;
  if (status === 401) {
    context.closed = true;
    context.handlers.onUnauthorized?.();
    context.handlers.onStatus?.("closed");
    return "stop";
  }
  if ([403, 404, 410].includes(status)) {
    context.closed = true;
    context.handlers.onAccessLost?.("会话不可用或已失效。");
    context.handlers.onStatus?.("closed");
    return "stop";
  }
  if (status === 429) {
    const waitMs = Math.max(
      parseRetryAfter(response.headers.get("Retry-After")) ?? 0,
      retryDelay(context.attempt),
    );
    context.attempt = Math.min(context.attempt + 1, 5);
    scheduleReconnect(context, waitMs);
    return "retry";
  }
  if (!response.ok || response.body === null) {
    throw new Error(`SSE_HTTP_${status}`);
  }
  return "read";
}

async function readResponse(
  context: StreamContext,
  body: ReadableStream<Uint8Array>,
  generation: number,
  signal: AbortSignal,
) {
  const reader = body.getReader();
  const decoder = new TextDecoder();
  const parser = new SseParser();
  try {
    while (!context.closed && generation === context.generation) {
      const { value, done } = await reader.read();
      if (done) break;
      if (!value) continue;
      const frames = parser.feed(decoder.decode(value, { stream: true }));
      if (await processFrames(context, frames, generation, signal)) return;
    }
    if (context.closed || generation !== context.generation) return;
    if (await processFrames(context, parser.end(), generation, signal)) return;
    await reader.cancel().catch(() => undefined);
  } finally {
    reader.releaseLock();
  }
}

async function processFrames(
  context: StreamContext,
  frames: readonly SseFrame[],
  generation: number,
  signal: AbortSignal,
): Promise<boolean> {
  for (const frame of frames) {
    if (context.closed || generation !== context.generation) return true;
    const event: QaStreamEvent = {
      id: frame.id,
      event: frame.event,
      data: parseJson(frame.data),
    };
    // A sync may need an HTTP page. Do not apply later deltas before that page.
    const decision = (await context.handlers.onEvent?.(event, generation, signal)) ?? "continue";
    if (context.closed || generation !== context.generation || signal.aborted) return true;
    if (handleDecision(context, event, decision)) return true;
  }
  return false;
}

function handleDecision(
  context: StreamContext,
  event: QaStreamEvent,
  decision: QaStreamDecision,
): boolean {
  if (decision === "reconnect") {
    context.controller?.abort();
    context.generation += 1;
    scheduleReconnect(context, 120);
    return true;
  }
  if (decision === "stop") {
    closeStream(context);
    return true;
  }
  if (event.id !== null) context.lastEventId = event.id;
  if (event.event === "session_deleted") {
    context.handlers.onDeleted?.();
    closeStream(context);
    return true;
  }
  if (event.event === "subscription_closed") {
    closeStream(context);
    return true;
  }
  return false;
}

function parseJson(raw: string): unknown {
  try {
    return JSON.parse(raw) as unknown;
  } catch {
    return null;
  }
}
