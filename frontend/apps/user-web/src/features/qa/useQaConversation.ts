import { useQueryClient } from "@tanstack/react-query";
import { useCallback, useEffect, useRef, useState } from "react";
import {
  clearProtectedCaches,
  identityQueryKey,
  protectedQueryKey,
  type Identity,
} from "../../identity";
import { qaApi } from "./api";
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
      callbacks.update(result.state);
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

  useEffect(() => {
    if (!sessionId || !identity) {
      streamRef.current?.close();
      streamRef.current = null;
      conversationRef.current = null;
      setConversation(null);
      setLoading(false);
      setLoadError(null);
      setDeleted(false);
      setStreamStatus("idle");
      return;
    }
    const cancellation: Cancellation = { cancelled: false };
    setDeleted(false);
    setLoading(true);
    setLoadError(null);
    setStreamStatus("connecting");
    conversationRef.current = null;
    setConversation(null);
    streamRef.current?.close();
    streamRef.current = null;
    const callbacks: StreamCallbacks = {
      update: updateConversation,
      setStatus: setStreamStatus,
      setDeleted,
      onUnauthorized: () => {
        queryClient.setQueryData(identityQueryKey, null);
        clearProtectedCaches(queryClient);
      },
      onAccessLost: (message) => {
        conversationRef.current = null;
        setConversation(null);
        setLoadError(new Error(message));
        setStreamStatus("closed");
      },
      onTerminal: () => {
        if (!identity) return;
        void queryClient.invalidateQueries({
          queryKey: protectedQueryKey(identity, "qa", "quota"),
        });
      },
      onDeleted: () => onDeletedRef.current?.(),
    };
    void openSession(sessionId, callbacks, conversationRef, streamRef, cancellation)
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
      streamRef.current?.close();
      streamRef.current = null;
    };
  }, [identity, sessionId, reloadTick, updateConversation]);

  const reload = useCallback(() => setReloadTick((value) => value + 1), []);
  return {
    conversation,
    snapshot: conversation?.snapshot ?? null,
    watermark: conversation?.watermark ?? "0",
    answerNotices: conversation?.answerNotices ?? {},
    loading,
    loadError,
    streamStatus,
    deleted,
    applySnapshot,
    reload,
  };
}
