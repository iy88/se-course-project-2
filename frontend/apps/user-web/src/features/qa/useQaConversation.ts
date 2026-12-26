import { useQueryClient } from "@tanstack/react-query";
import { useCallback, useEffect, useRef, useState } from "react";
import type { Identity } from "../../identity";
import {
  beginConversation,
  createReverifier,
  createStreamCallbacks,
  openSession,
  resetIdleConversation,
  type ConversationSetters,
} from "./conversation-session";
import { applyHttpSnapshot, type QaConversationState } from "./stream";
import type { QaStreamHandle } from "./sse-client";
import type { QaSessionSnapshot, QaSseStatus } from "./types";
import { useOlderMessages } from "./useOlderMessages";

type ConnectionArgs = {
  queryClient: ReturnType<typeof useQueryClient>;
  identity: Identity | null;
  sessionId: string | null;
  reloadTick: number;
  conversationRef: { current: QaConversationState | null };
  streamRef: { current: QaStreamHandle | null };
  epochRef: { current: number };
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
    epochRef,
    onDeletedRef,
    updateConversation,
    setters,
  } = args;
  const { setLoading, setLoadError, setStreamStatus } = setters;
  useEffect(() => {
    if (!sessionId || !identity) {
      epochRef.current += 1;
      resetIdleConversation({ streamRef, conversationRef, setters });
      return;
    }
    const activeSessionId = sessionId;
    const activeIdentity = identity;
    const started = beginConversation({ conversationRef, streamRef, epochRef, setters });
    const { cancellation, verification, sessionEpoch, clearConversation, invalidateRequests } =
      started;
    const reverifyAfterClose = createReverifier({
      queryClient,
      sessionId: activeSessionId,
      conversationRef,
      cancellation,
      verification,
      epochRef,
      updateConversation,
      ...setters,
    });
    const callbacks = createStreamCallbacks({
      queryClient,
      identity: activeIdentity,
      cancellation,
      update: updateConversation,
      clearConversation,
      invalidateRequests,
      onSubscriptionClosed: reverifyAfterClose,
      onDeleted: () => onDeletedRef.current?.(),
      ...setters,
    });
    void openSession(
      activeSessionId,
      callbacks,
      conversationRef,
      streamRef,
      cancellation,
      epochRef,
      sessionEpoch,
    )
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
      cancellation.controller.abort();
      verification.id += 1;
      epochRef.current += 1;
      streamRef.current?.close();
      streamRef.current = null;
    };
  }, [
    queryClient,
    identity,
    sessionId,
    reloadTick,
    updateConversation,
    setLoading,
    setLoadError,
    setStreamStatus,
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
  const epochRef = useRef(0);
  const sessionIdRef = useRef(sessionId);
  sessionIdRef.current = sessionId;
  const onDeletedRef = useRef(onDeleted);
  onDeletedRef.current = onDeleted;

  const updateConversation = useCallback((next: QaConversationState) => {
    conversationRef.current = next;
    setConversation(next);
  }, []);

  const applySnapshot = useCallback(
    (incoming: QaSessionSnapshot, epoch?: number): boolean => {
      if (epoch !== undefined && epoch !== epochRef.current) return false;
      if (incoming.sessionId !== sessionIdRef.current) return false;
      const applied = applyHttpSnapshot(conversationRef.current, incoming);
      if (applied.applied) updateConversation(applied.state);
      return applied.applied;
    },
    [updateConversation],
  );

  const epoch = useCallback(() => epochRef.current, []);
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
    epochRef,
    onDeletedRef,
    updateConversation,
    setters,
  });

  const olderMessages = useOlderMessages(
    conversation?.snapshot ?? null,
    conversationRef,
    epochRef,
    updateConversation,
  );
  const reload = useCallback(() => setReloadTick((value) => value + 1), []);
  return {
    conversation,
    olderMessages,
    snapshot: conversation?.snapshot ?? null,
    watermark: conversation?.watermark ?? "0",
    answerNotices: conversation?.answerNotices ?? {},
    loading,
    loadError,
    streamStatus,
    reconnectAvailable,
    deleted,
    applySnapshot,
    epoch,
    reload,
  };
}
