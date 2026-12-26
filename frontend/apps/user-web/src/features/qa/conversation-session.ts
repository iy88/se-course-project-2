import { ApiError } from "@project2/api-client";
import type { QueryClient } from "@tanstack/react-query";
import {
  clearProtectedCaches,
  identityQuery,
  identityQueryKey,
  protectedQueryKey,
  type Identity,
} from "../../identity";
import { api } from "../../api";
import { qaErrorMessage } from "./api";
import { connectQaStream, type QaStreamHandle } from "./sse-client";
import { applyHttpSnapshot, applyStreamEvent, type QaConversationState } from "./stream";
import { markQaPerformance, measureQaPerformance } from "./telemetry";
import type { QaSseStatus } from "./types";

export type Cancellation = { cancelled: boolean; controller: AbortController };

export type StreamCallbacks = {
  update: (state: QaConversationState) => void;
  setStatus: (status: QaSseStatus) => void;
  setDeleted: (deleted: boolean) => void;
  onUnauthorized: () => void;
  onAccessLost: (message: string) => void;
  onSubscriptionClosed: () => void;
  onTerminal: () => void;
  onDeleted: () => void;
};

export type ConversationSetters = {
  setConversation: (value: QaConversationState | null) => void;
  setLoading: (value: boolean) => void;
  setLoadError: (value: unknown) => void;
  setStreamStatus: (value: QaSseStatus) => void;
  setReconnectAvailable: (value: boolean) => void;
  setDeleted: (value: boolean) => void;
};

export type VerifyContext = {
  queryClient: QueryClient;
  sessionId: string;
  priorState: QaConversationState | null;
  cancellation: Cancellation;
  isCurrent: () => boolean;
  onRestore: (state: QaConversationState) => void;
  onLost: () => void;
  onError: (error: Error) => void;
};

export type ReverifyArgs = ConversationSetters & {
  queryClient: QueryClient;
  sessionId: string;
  conversationRef: { current: QaConversationState | null };
  cancellation: Cancellation;
  verification: { id: number };
  epochRef: { current: number };
  updateConversation: (state: QaConversationState) => void;
};

export type CallbackArgs = ConversationSetters & {
  queryClient: QueryClient;
  identity: Identity;
  cancellation: Cancellation;
  update: (state: QaConversationState) => void;
  clearConversation: () => void;
  invalidateRequests: () => void;
  onSubscriptionClosed: () => void;
  onDeleted: () => void;
};

type StreamEvent = Parameters<NonNullable<Parameters<typeof connectQaStream>[2]["onEvent"]>>[0];

function observeStreamEvent(callbacks: StreamCallbacks, eventName: string) {
  if (eventName === "completed" || eventName === "failed" || eventName === "query_usage_updated") {
    callbacks.onTerminal();
  }
  if (eventName === "delta") {
    markQaPerformance("first-visible");
    measureQaPerformance("accepted-to-first-visible", "generation-accepted", "first-visible");
  }
  if (eventName === "snapshot") {
    markQaPerformance("reconnect-first-screen");
    measureQaPerformance(
      "reconnect-start-to-first-screen",
      "reconnect-start",
      "reconnect-first-screen",
    );
  }
}

function dispatchStreamEvent(
  callbacks: StreamCallbacks,
  current: QaConversationState,
  event: StreamEvent,
) {
  const result = applyStreamEvent(current, event);
  if (result.result.effect === "reconnect") {
    callbacks.setStatus("reconnecting");
    return "reconnect" as const;
  }
  if (result.result.effect === "stop") {
    callbacks.onSubscriptionClosed();
    return "stop" as const;
  }
  const changed = result.state !== current;
  if (changed) callbacks.update(result.state);
  if (changed) observeStreamEvent(callbacks, event.event);
  if (result.result.effect === "deleted") callbacks.setDeleted(true);
  return "continue" as const;
}

function needsPage(current: QaConversationState, event: StreamEvent) {
  if (event.id === null || !/^[0-9]+$/u.test(event.id)) throw new Error("Invalid sync cursor");
  const revision = (event.data as { historyRevision?: string } | null)?.historyRevision;
  return (
    BigInt(event.id) > BigInt(current.watermark) ||
    (revision !== undefined && BigInt(revision) > BigInt(current.snapshot.historyRevision))
  );
}

// Only a contiguous path notification proves that no usage event was skipped.
// Checkpoints carry historyRevision and may span arbitrary events during a disconnect.
function isSinglePathChange(current: QaConversationState, event: StreamEvent, throughSeq: string) {
  return (
    event.id === throughSeq &&
    BigInt(throughSeq) === BigInt(current.watermark) + 1n &&
    (event.data as { historyRevision?: string } | null)?.historyRevision === undefined
  );
}

function syncFailure(callbacks: StreamCallbacks, error: unknown) {
  if (!(error instanceof ApiError)) throw error;
  if (error.status === 401) callbacks.onUnauthorized();
  else if ([403, 404, 410].includes(error.status ?? 0))
    callbacks.onAccessLost("会话不可用或已失效。");
  else throw error;
  return "stop" as const;
}

export function streamEventHandler(
  callbacks: StreamCallbacks,
  conversationRef: { current: QaConversationState | null },
  streamRef: { current: QaStreamHandle | null },
  cancellation: Cancellation,
) {
  return async (event: StreamEvent, generation: number, signal: AbortSignal) => {
    const stale = () =>
      signal.aborted || cancellation.cancelled || streamRef.current?.generation() !== generation;
    const current = conversationRef.current;
    if (stale() || !current) return "continue" as const;
    if (event.event !== "sync") return dispatchStreamEvent(callbacks, current, event);
    if (needsPage(current, event)) {
      try {
        const page = await api.qa.getSession(current.snapshot.sessionId, undefined, signal);
        const latest = conversationRef.current;
        if (stale() || !latest) return "continue" as const;
        const decision = dispatchStreamEvent(callbacks, latest, {
          event: isSinglePathChange(latest, event, page.throughSeq) ? "path_changed" : "snapshot",
          id: page.throughSeq,
          data: page,
        });
        if (conversationRef.current && needsPage(conversationRef.current, event))
          return "reconnect" as const;
        return decision;
      } catch (error) {
        if (stale()) return "continue" as const;
        return syncFailure(callbacks, error);
      }
    }
    observeStreamEvent(callbacks, "snapshot");
    return "continue" as const;
  };
}

export async function openSession(
  sessionId: string,
  callbacks: StreamCallbacks,
  conversationRef: { current: QaConversationState | null },
  streamRef: { current: QaStreamHandle | null },
  cancellation: Cancellation,
  epochRef: { current: number },
  sessionEpoch: number,
) {
  // StrictMode replays setup and cleanup synchronously. Only start the surviving request.
  await Promise.resolve();
  if (cancellation.cancelled || epochRef.current !== sessionEpoch) return;
  const snapshot = await api.qa.getSession(sessionId, undefined, cancellation.controller.signal);
  if (cancellation.cancelled || epochRef.current !== sessionEpoch) return;
  const applied = applyHttpSnapshot(conversationRef.current, snapshot);
  const initial = applied.state;
  if (applied.applied || conversationRef.current === null) callbacks.update(initial);
  const handle = connectQaStream(sessionId, initial.lastEventId, {
    onStatus: (status) => {
      if (!cancellation.cancelled && epochRef.current === sessionEpoch) {
        callbacks.setStatus(status);
      }
    },
    onEvent: streamEventHandler(callbacks, conversationRef, streamRef, cancellation),
    onUnauthorized: () => {
      if (!cancellation.cancelled) callbacks.onUnauthorized();
    },
    onAccessLost: (message) => {
      if (!cancellation.cancelled) callbacks.onAccessLost(message);
    },
    onDeleted: () => {
      if (cancellation.cancelled) return;
      callbacks.setDeleted(true);
      callbacks.onDeleted();
    },
    onError: () => undefined,
  });
  if (cancellation.cancelled || epochRef.current !== sessionEpoch) handle.close();
  else streamRef.current = handle;
}

async function verifyAfterClose(context: VerifyContext) {
  try {
    const nextIdentity = await context.queryClient.fetchQuery({ ...identityQuery, staleTime: 0 });
    if (context.cancellation.cancelled || !context.isCurrent()) return;
    if (!nextIdentity) {
      context.queryClient.setQueryData(identityQueryKey, null);
      clearProtectedCaches(context.queryClient);
      context.onLost();
      return;
    }
    const snapshot = await api.qa.getSession(
      context.sessionId,
      undefined,
      context.cancellation.controller.signal,
    );
    if (context.cancellation.cancelled || !context.isCurrent()) return;
    const restored = applyHttpSnapshot(context.priorState, snapshot);
    context.onRestore(
      restored.applied || context.priorState === null ? restored.state : context.priorState,
    );
  } catch (failure) {
    if (context.cancellation.cancelled || !context.isCurrent()) return;
    context.onError(new Error(qaErrorMessage(failure)));
  }
}

export function createReverifier(args: ReverifyArgs) {
  return () => {
    const token = ++args.verification.id;
    args.epochRef.current += 1;
    const verificationEpoch = args.epochRef.current;
    const priorState = args.conversationRef.current;
    args.conversationRef.current = null;
    args.setConversation(null);
    args.setLoading(true);
    args.setLoadError(null);
    args.setStreamStatus("reconnecting");
    void verifyAfterClose({
      queryClient: args.queryClient,
      sessionId: args.sessionId,
      priorState,
      cancellation: args.cancellation,
      isCurrent: () =>
        token === args.verification.id && args.epochRef.current === verificationEpoch,
      onRestore: (next) => {
        args.updateConversation(next);
        args.setLoading(false);
        args.setStreamStatus("closed");
        args.setReconnectAvailable(true);
      },
      onLost: () => {
        args.setLoading(false);
        args.setReconnectAvailable(false);
        args.setStreamStatus("closed");
        args.setLoadError(new Error("登录状态已失效，请重新登录。"));
      },
      onError: (error) => {
        args.conversationRef.current = null;
        args.setConversation(null);
        args.setLoading(false);
        args.setReconnectAvailable(false);
        args.setStreamStatus("closed");
        args.setLoadError(error);
      },
    });
  };
}

export function createStreamCallbacks(args: CallbackArgs): StreamCallbacks {
  return {
    update: args.update,
    setStatus: args.setStreamStatus,
    setDeleted: args.setDeleted,
    onUnauthorized: () => {
      args.invalidateRequests();
      args.queryClient.setQueryData(identityQueryKey, null);
      clearProtectedCaches(args.queryClient);
      args.setReconnectAvailable(false);
      if (typeof window !== "undefined") {
        const current = `${window.location.pathname}${window.location.search}`;
        if (current !== "/login" && !current.startsWith("/login?")) {
          window.location.assign(`/login?redirect=${encodeURIComponent(current)}`);
        }
      }
    },
    onAccessLost: (message) => {
      args.invalidateRequests();
      clearProtectedCaches(args.queryClient);
      args.clearConversation();
      args.setReconnectAvailable(false);
      args.setStreamStatus("closed");
      args.setLoadError(new Error(message));
    },
    onSubscriptionClosed: () => {
      if (!args.cancellation.cancelled) args.onSubscriptionClosed();
    },
    onTerminal: () => {
      void args.queryClient.invalidateQueries({
        queryKey: protectedQueryKey(args.identity, "llm-quota"),
      });
    },
    onDeleted: () => {
      args.invalidateRequests();
      args.onDeleted();
    },
  };
}

export function resetIdleConversation(args: {
  streamRef: { current: QaStreamHandle | null };
  conversationRef: { current: QaConversationState | null };
  setters: ConversationSetters;
}) {
  args.streamRef.current?.close();
  args.streamRef.current = null;
  args.conversationRef.current = null;
  args.setters.setConversation(null);
  args.setters.setLoading(false);
  args.setters.setLoadError(null);
  args.setters.setReconnectAvailable(false);
  args.setters.setDeleted(false);
  args.setters.setStreamStatus("idle");
}

export function beginConversation(args: {
  conversationRef: { current: QaConversationState | null };
  streamRef: { current: QaStreamHandle | null };
  epochRef: { current: number };
  setters: ConversationSetters;
}) {
  args.setters.setDeleted(false);
  args.setters.setReconnectAvailable(false);
  args.setters.setLoading(true);
  args.setters.setLoadError(null);
  args.setters.setStreamStatus("connecting");
  args.conversationRef.current = null;
  args.setters.setConversation(null);
  args.streamRef.current?.close();
  args.streamRef.current = null;
  return {
    cancellation: { cancelled: false, controller: new AbortController() },
    verification: { id: 0 },
    sessionEpoch: args.epochRef.current,
    clearConversation: () => {
      args.conversationRef.current = null;
      args.setters.setConversation(null);
    },
    invalidateRequests: () => {
      args.epochRef.current += 1;
    },
  };
}
