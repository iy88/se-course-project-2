import { useEffect, useState } from "react";
import type { CitationTarget, FeedbackTarget } from "./useConversationActions";
import type { QaUserMessage } from "./types";
import { useMediaQuery } from "./workspace-utils";

type UiDeps = {
  pendingDelete: QaUserMessage | null;
  citationPanel: CitationTarget | null;
  feedbackTarget: FeedbackTarget | null;
  onCloseDelete: () => void;
  onCloseFeedback: () => void;
  onCloseCitation: () => void;
  setCitationPanel: (value: CitationTarget | null) => void;
};

export function useWorkspaceUi(deps: UiDeps) {
  const [historyCollapsed, setHistoryCollapsed] = useState(false);
  const [mobileHistoryOpen, setMobileHistoryOpen] = useState(false);
  const isMobile = useMediaQuery("(max-width: 760px)");
  const { pendingDelete, citationPanel, feedbackTarget } = deps;

  useEffect(() => {
    if (!pendingDelete && !citationPanel && !mobileHistoryOpen && !feedbackTarget) return;
    const onKeyDown = (event: KeyboardEvent) => {
      if (event.key !== "Escape") return;
      if (pendingDelete) deps.onCloseDelete();
      else if (feedbackTarget) deps.onCloseFeedback();
      else if (citationPanel) deps.onCloseCitation();
      else if (mobileHistoryOpen) setMobileHistoryOpen(false);
    };
    document.addEventListener("keydown", onKeyDown);
    return () => document.removeEventListener("keydown", onKeyDown);
  }, [pendingDelete, feedbackTarget, citationPanel, mobileHistoryOpen, deps]);

  useEffect(() => {
    if (!isMobile) setMobileHistoryOpen(false);
  }, [isMobile]);

  function openCitation(citationId: string, answerVersionId: string) {
    deps.setCitationPanel({ citationId, answerVersionId });
    if (isMobile) setMobileHistoryOpen(false);
  }

  function openMobileHistory() {
    deps.setCitationPanel(null);
    setMobileHistoryOpen(true);
  }

  return {
    isMobile,
    historyCollapsed,
    setHistoryCollapsed,
    mobileHistoryOpen,
    setMobileHistoryOpen,
    openCitation,
    openMobileHistory,
  };
}
