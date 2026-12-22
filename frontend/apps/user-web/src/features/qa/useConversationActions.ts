import { useState } from "react";
import { api } from "../../api";
import { qaErrorMessage, snapshotFromError } from "./api";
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

  function applyFailure(failure: unknown, requestEpoch: number) {
    if (gateway.conversation.epoch() !== requestEpoch) return;
    const errorSnapshot = snapshotFromError(failure);
    if (errorSnapshot) gateway.conversation.applySnapshot(errorSnapshot, requestEpoch);
    setActionError(qaErrorMessage(failure));
  }

  async function activateAnswer(answerVersionId: string) {
    if (!gateway.activeSessionId || !gateway.snapshot) return;
    const requestEpoch = gateway.conversation.epoch();
    setActionError(null);
    setNotice(null);
    try {
      const updated = await api.qa.activateAnswer(gateway.activeSessionId, {
        answerVersionId,
        expectedHistoryRevision: gateway.snapshot.historyRevision,
      });
      if (!gateway.conversation.applySnapshot(updated, requestEpoch)) return;
      setCitationPanel(null);
    } catch (failure) {
      applyFailure(failure, requestEpoch);
    }
  }

  async function confirmDeleteMessage() {
    if (!gateway.activeSessionId || !gateway.snapshot || !pendingDelete) return;
    const requestEpoch = gateway.conversation.epoch();
    setActionError(null);
    setNotice(null);
    try {
      const updated = await api.qa.deleteUserMessage(
        gateway.activeSessionId,
        pendingDelete.messageId,
        gateway.snapshot.historyRevision,
      );
      if (!gateway.conversation.applySnapshot(updated, requestEpoch)) return;
      setPendingDelete(null);
      setCitationPanel(null);
      gateway.invalidateHistory();
    } catch (failure) {
      setPendingDelete(null);
      applyFailure(failure, requestEpoch);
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
