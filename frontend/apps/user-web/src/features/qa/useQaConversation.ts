import { useQueryClient } from "@tanstack/react-query";
import { useCallback, useEffect, useRef, useState } from "react";
import {
  clearProtectedCaches,
  identityQuery,
  identityQueryKey,
  protectedQueryKey,
  type Identity,
} from "../../identity";
import { qaApi, qaErrorMessage } from "./api";
import { connectQaStream, type QaStreamHandle } from "./sse-client";
import { applyHttpSnapshot, applyStreamEvent, type QaConversationState } from "./stream";
import type { QaSessionSnapshot, QaSseStatus } from "./types";

type Cancellation = { cancelled: boolean };

type StreamCallbacks = {
  update: (state: QaConversationState) => void;
  setStatus: (status: QaSseStatus) => void;
  setDeleted: (deleted: boolean) => void;
  onUnauthorized: () => void;
  onAccessLost: (message: string) => void;
  onSubscriptionClosed: () => void;
  onTerminal: () => void;
  onDeleted: () => void;
};

function streamEventHandler(
  callbacks: StreamCallbacks,
  conversationRef: { current: QaConversationState | null },
  streamRef: { current: QaStreamHandle | null },
  cancellation: Cancellation,
) {
  return (
    event: Parameters<NonNullable<Parameters<typeof connectQaStream>[2]["onEvent"]>>[0],
    generation: number,
  ) => {
    if (cancellation.cancelled || streamRef.current?.generation() !== generation) {
      return "continue" as const;
    }
    const current = conversationRef.current;
    if (!current) return "continue" as const;
    const result = applyStreamEvent(current, event);
    if (result.result.effect === "reconnect") {
      callbacks.setStatus("reconnecting");
      return "reconnect" as const;
    }
    if (result.result.effect === "stop") {
      callbacks.onSubscriptionClosed();
      return "stop" as const;
    }
    callbacks.update(result.state);
    if (event.event === "completed" || event.event === "failed") {
      callbacks.onTerminal();
    }
    if (result.result.effect === "deleted") {
      callbacks.setDeleted(true);
    }
    return "continue" as const;
  };
}

async function openSession(
  sessionId: string,
  callbacks: StreamCallbacks,
  conversationRef: { current: QaConversationState | null },
  streamRef: { current: QaStreamHandle | null },
  cancellation: Cancellation,
) {
  const snapshot = await qaApi.getSession(sessionId);
  if (cancellation.cancelled) return;
  const applied = applyHttpSnapshot(conversationRef.current, snapshot);
  const initial = applied.state;
  if (applied.applied || conversationRef.current === null) callbacks.update(initial);
  const handle = connectQaStream(sessionId, initial.lastEventId, {
    onStatus: (status) => {
      if (!cancellation.cancelled) callbacks.setStatus(status);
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
  if (cancellation.cancelled) handle.close();
  else streamRef.current = handle;
}

type ConversationSetters = {
  setConversation: (value: QaConversationState | null) => void;
  setLoading: (value: boolean) => void;
  setLoadError: (value: unknown) => void;
  setStreamStatus: (value: QaSseStatus) => void;
  setReconnectAvailable: (value: boolean) => void;
  setDeleted: (value: boolean) => void;
};

type VerifyContext = {
  queryClient: ReturnType<typeof useQueryClient>;
  sessionId: string;
  priorState: QaConversationState | null;
  cancellation: Cancellation;
  isCurrent: () => boolean;
  onRestore: (state: QaConversationState) => void;
  onLost: () => void;
  onError: (error: Error) => void;
};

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
    const snapshot = await qaApi.getSession(context.sessionId);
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

type ReverifyArgs = ConversationSetters & {
  queryClient: ReturnType<typeof useQueryClient>;
  sessionId: string;
  conversationRef: { current: QaConversationState | null };
  cancellation: Cancellation;
  verification: { id: number };
  updateConversation: (state: QaConversationState) => void;
};

function createReverifier(args: ReverifyArgs) {
  return () => {
    const token = ++args.verification.id;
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
      isCurrent: () => token === args.verification.id,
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

type CallbackArgs = ConversationSetters & {
  queryClient: ReturnType<typeof useQueryClient>;
  identity: Identity;
  cancellation: Cancellation;
  update: (state: QaConversationState) => void;
  clearConversation: () => void;
  onSubscriptionClosed: () => void;
  onDeleted: () => void;
};

function createStreamCallbacks(args: CallbackArgs): StreamCallbacks {
  return {
    update: args.update,
    setStatus: args.setStreamStatus,
    setDeleted: args.setDeleted,
    onUnauthorized: () => {
      args.queryClient.setQueryData(identityQueryKey, null);
      clearProtectedCaches(args.queryClient);
      args.setReconnectAvailable(false);
    },
    onAccessLost: (message) => {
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
        queryKey: protectedQueryKey(args.identity, "qa", "quota"),
      });
    },
    onDeleted: args.onDeleted,
  };
}

type ConnectionArgs = {
  queryClient: ReturnType<typeof useQueryClient>;
  identity: Identity | null;
  sessionId: string | null;
  reloadTick: number;
  conversationRef: { current: QaConversationState | null };
  streamRef: { current: QaStreamHandle | null };
  onDeletedRef: { current: (() => void) | undefined };
  updateConversation: (state: QaConversationState) => void;
  setters: ConversationSetters;
};

function useConversationConnection(args: ConnectionArgs) {
  const {
    queryClient,
    identity,
    sessionId,
    reloadTick,
    conversationRef,
    streamRef,
    onDeletedRef,
    updateConversation,
    setters,
  } = args;
  const {
    setConversation,
    setLoading,
    setLoadError,
    setStreamStatus,
    setReconnectAvailable,
    setDeleted,
  } = setters;
  useEffect(() => {
    if (!sessionId || !identity) {
      streamRef.current?.close();
      streamRef.current = null;
      conversationRef.current = null;
      setConversation(null);
      setLoading(false);
      setLoadError(null);
      setReconnectAvailable(false);
      setDeleted(false);
      setStreamStatus("idle");
      return;
    }
    const activeSessionId = sessionId;
    const activeIdentity = identity;
    const cancellation: Cancellation = { cancelled: false };
    const verification = { id: 0 };
    setDeleted(false);
    setReconnectAvailable(false);
    setLoading(true);
    setLoadError(null);
    setStreamStatus("connecting");
    conversationRef.current = null;
    setConversation(null);
    streamRef.current?.close();
    streamRef.current = null;
    const clearConversation = () => {
      conversationRef.current = null;
      setConversation(null);
    };
    const reverifyAfterClose = createReverifier({
      queryClient,
      sessionId: activeSessionId,
      conversationRef,
      cancellation,
      verification,
      updateConversation,
      ...setters,
    });
    const callbacks = createStreamCallbacks({
      queryClient,
      identity: activeIdentity,
      cancellation,
      update: updateConversation,
      clearConversation,
      onSubscriptionClosed: reverifyAfterClose,
      onDeleted: () => onDeletedRef.current?.(),
      ...setters,
    });
    void openSession(activeSessionId, callbacks, conversationRef, streamRef, cancellation)
      .catch((failure) => {
        if (cancellation.cancelled) return;
        setLoadError(failure);
        setStreamStatus("closed");
      })
      .finally(() => {
        if (!cancellation.cancelled) setLoading(false);
      });
    return () => {
      cancellation.cancelled = true;
      verification.id += 1;
      streamRef.current?.close();
      streamRef.current = null;
    };
  }, [
    queryClient,
    identity,
    sessionId,
    reloadTick,
    updateConversation,
    setConversation,
    setLoading,
    setLoadError,
    setStreamStatus,
    setReconnectAvailable,
    setDeleted,
  ]);
}

export function useQaConversation(
  identity: Identity | null,
  sessionId: string | null,
  onDeleted?: () => void,
) {
  const queryClient = useQueryClient();
  const [conversation, setConversation] = useState<QaConversationState | null>(null);
  const [loading, setLoading] = useState(false);
  const [loadError, setLoadError] = useState<unknown>(null);
  const [streamStatus, setStreamStatus] = useState<QaSseStatus>("idle");
  const [reconnectAvailable, setReconnectAvailable] = useState(false);
  const [deleted, setDeleted] = useState(false);
  const [reloadTick, setReloadTick] = useState(0);
  const conversationRef = useRef<QaConversationState | null>(null);
  const streamRef = useRef<QaStreamHandle | null>(null);
  const onDeletedRef = useRef(onDeleted);
  onDeletedRef.current = onDeleted;

  const updateConversation = useCallback((next: QaConversationState) => {
    conversationRef.current = next;
    setConversation(next);
  }, []);

  const applySnapshot = useCallback(
    (incoming: QaSessionSnapshot): boolean => {
      const applied = applyHttpSnapshot(conversationRef.current, incoming);
      if (applied.applied) updateConversation(applied.state);
      return applied.applied;
    },
    [updateConversation],
  );

  const setters: ConversationSetters = {
    setConversation,
    setLoading,
    setLoadError,
    setStreamStatus,
    setReconnectAvailable,
    setDeleted,
  };
  useConversationConnection({
    queryClient,
    identity,
    sessionId,
    reloadTick,
    conversationRef,
    streamRef,
    onDeletedRef,
    updateConversation,
    setters,
  });

  const reload = useCallback(() => setReloadTick((value) => value + 1), []);
  return {
    conversation,
    snapshot: conversation?.snapshot ?? null,
    watermark: conversation?.watermark ?? "0",
    answerNotices: conversation?.answerNotices ?? {},
    loading,
    loadError,
    streamStatus,
    reconnectAvailable,
    deleted,
    applySnapshot,
    reload,
  };
}
