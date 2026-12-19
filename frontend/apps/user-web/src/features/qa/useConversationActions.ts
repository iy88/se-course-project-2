import { useState } from "react";
import { qaApi, qaErrorMessage, snapshotFromError } from "./api";
import type { QaUserMessage } from "./types";
import { copyAnswerText } from "./workspace-requests";
import type { useQaGateway } from "./useQaGateway";

type Gateway = ReturnType<typeof useQaGateway>;

export type FeedbackTarget = { targetType: "answer" | "citation"; targetId: string };
export type CitationTarget = { citationId: string; answerVersionId: string };

export function useConversationActions(
  gateway: Gateway,
  setActionError: (message: string | null) => void,
  setNotice: (message: string | null) => void,
) {
  const [pendingDelete, setPendingDelete] = useState<QaUserMessage | null>(null);
  const [citationPanel, setCitationPanel] = useState<CitationTarget | null>(null);
  const [feedbackTarget, setFeedbackTarget] = useState<FeedbackTarget | null>(null);

  function applyFailure(failure: unknown) {
    const errorSnapshot = snapshotFromError(failure);
    if (errorSnapshot) gateway.conversation.applySnapshot(errorSnapshot);
    setActionError(qaErrorMessage(failure));
  }

  async function activateAnswer(answerVersionId: string) {
    if (!gateway.activeSessionId || !gateway.snapshot) return;
    setActionError(null);
    setNotice(null);
    try {
      const updated = await qaApi.activateAnswer(gateway.activeSessionId, {
        answerVersionId,
        expectedHistoryRevision: gateway.snapshot.historyRevision,
      });
      gateway.conversation.applySnapshot(updated);
      setCitationPanel(null);
    } catch (failure) {
      applyFailure(failure);
    }
  }

  async function confirmDeleteMessage() {
    if (!gateway.activeSessionId || !gateway.snapshot || !pendingDelete) return;
    setActionError(null);
    setNotice(null);
    try {
      const updated = await qaApi.deleteMessage(
        gateway.activeSessionId,
        pendingDelete.messageId,
        gateway.snapshot.historyRevision,
      );
      gateway.conversation.applySnapshot(updated);
      setPendingDelete(null);
      setCitationPanel(null);
      gateway.invalidateHistory();
    } catch (failure) {
      setPendingDelete(null);
      applyFailure(failure);
    }
  }

  return {
    pendingDelete,
    setPendingDelete,
    citationPanel,
    setCitationPanel,
    feedbackTarget,
    setFeedbackTarget,
    activateAnswer: (answerVersionId: string) => void activateAnswer(answerVersionId),
    confirmDeleteMessage: () => void confirmDeleteMessage(),
    copyAnswer: (messageId: string) =>
      copyAnswerText(gateway.snapshot, messageId, setNotice, setActionError),
  };
}
