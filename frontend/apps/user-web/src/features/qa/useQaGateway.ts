import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useCallback, useRef, useState } from "react";
import { protectedQueryKey, type Identity } from "../../identity";
import { api } from "../../api";
import { qaErrorMessage } from "./api";
import type { QaCreateSessionRequest } from "./types";
import { useQaConversation } from "./useQaConversation";

export function useQaGateway(
  identity: Identity,
  initialSessionId: string | null,
  initialOrigin: QaCreateSessionRequest | undefined,
  setActionError: (message: string | null) => void,
) {
  const queryClient = useQueryClient();
  const settings = useQuery({
    queryKey: protectedQueryKey(identity, "qa", "capabilities"),
    queryFn: ({ signal }) => api.qa.getCapabilities(signal),
    staleTime: 60_000,
    retry: 1,
  });
  const [createdSessionId, setCreatedSessionId] = useState<string | null>(null);
  const activeSessionId = initialSessionId ?? createdSessionId;
  const activeSessionRef = useRef<string | null>(activeSessionId);
  activeSessionRef.current = activeSessionId;
  const createPromiseRef = useRef<Promise<string> | null>(null);

  const invalidateHistory = useCallback(() => {
    void queryClient.invalidateQueries({ queryKey: protectedQueryKey(identity, "qa", "history") });
  }, [identity, queryClient]);

  const navigate = useCallback((target: string) => {
    window.location.assign(target);
  }, []);

  const onDeleted = useCallback(() => {
    invalidateHistory();
    navigate("/qa");
  }, [invalidateHistory, navigate]);

  const conversation = useQaConversation(identity, activeSessionId, onDeleted);

  const ensureSession = useCallback(async (): Promise<string> => {
    if (activeSessionRef.current) return activeSessionRef.current;
    if (createPromiseRef.current) return createPromiseRef.current;
    const created = api.qa
      .createSession(initialOrigin ?? { origin: "DIRECT" })
      .then((session) => {
        activeSessionRef.current = session.sessionId;
        setCreatedSessionId(session.sessionId);
        invalidateHistory();
        return session.sessionId;
      })
      .finally(() => {
        createPromiseRef.current = null;
      });
    createPromiseRef.current = created;
    return created;
  }, [initialOrigin, invalidateHistory]);

  const refreshSnapshot = useCallback(async () => {
    if (!activeSessionId) return;
    const requestEpoch = conversation.epoch();
    try {
      conversation.applySnapshot(await api.qa.getSession(activeSessionId), requestEpoch);
    } catch (failure) {
      if (conversation.epoch() === requestEpoch) setActionError(qaErrorMessage(failure));
    }
  }, [activeSessionId, conversation, setActionError]);

  return {
    activeSessionId,
    conversation,
    snapshot: conversation.snapshot,
    capabilities:
      conversation.snapshot?.generationOptionsCapabilities ??
      settings.data?.generationOptionsCapabilities ??
      null,
    attachmentLimits: settings.data?.attachmentLimits,
    ensureSession,
    refreshSnapshot,
    invalidateHistory,
    navigate,
  };
}
