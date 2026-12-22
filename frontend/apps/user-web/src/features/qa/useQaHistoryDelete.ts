import { useQueryClient } from "@tanstack/react-query";
import { useState } from "react";
import { protectedQueryKey, type Identity } from "../../identity";
import { api } from "../../api";
import { qaErrorMessage } from "./api";

async function removeSession(
  sessionId: string,
  identity: Identity | null,
  queryClient: ReturnType<typeof useQueryClient>,
  currentSessionId: string | null,
  onAfterDeleteCurrent?: () => void,
) {
  await api.qa.deleteSession(sessionId);
  if (identity) {
    await queryClient.invalidateQueries({ queryKey: protectedQueryKey(identity, "qa", "history") });
  }
  if (sessionId === currentSessionId) onAfterDeleteCurrent?.();
}

export function useQaHistoryDelete(
  identity: Identity | null,
  currentSessionId: string | null,
  onAfterDeleteCurrent?: () => void,
) {
  const queryClient = useQueryClient();
  const [confirmingId, setConfirmingId] = useState<string | null>(null);
  const [deletingId, setDeletingId] = useState<string | null>(null);
  const [deleteError, setDeleteError] = useState<string | null>(null);

  async function confirm(sessionId: string) {
    setDeletingId(sessionId);
    setDeleteError(null);
    try {
      await removeSession(sessionId, identity, queryClient, currentSessionId, onAfterDeleteCurrent);
      setConfirmingId(null);
    } catch (failure) {
      setDeleteError(qaErrorMessage(failure));
    } finally {
      setDeletingId(null);
    }
  }

  return {
    confirmingId,
    deletingId,
    deleteError,
    requestDelete: (sessionId: string) => {
      setConfirmingId(sessionId);
      setDeleteError(null);
    },
    cancelDelete: () => setConfirmingId(null),
    confirmDelete: (sessionId: string) => void confirm(sessionId),
  };
}
