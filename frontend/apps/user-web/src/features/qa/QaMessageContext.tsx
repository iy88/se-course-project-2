import { useAuiState } from "@assistant-ui/react";
import { createContext, useContext, type ComponentType, type PropsWithChildren } from "react";
import type { AttachmentCardProps, CitationMarkProps } from "./component-types";
import type {
  QaAssistantMessage,
  QaCitationView,
  QaMessage,
  QaSessionSnapshot,
  QaSiblingNavigation,
  QaUserMessage,
} from "./types";

export type QaMessageAnswerNotice = { message?: string; retryable?: boolean };

export type QaMessageViewValue = {
  sessionId: string | null;
  archived: boolean;
  busy: boolean;
  answerNotices: Record<string, QaMessageAnswerNotice>;
  siblings: Map<string, QaSiblingNavigation>;
  snapshot: QaSessionSnapshot | null;
  citations: readonly QaCitationView[];
  thinkingOpen: Readonly<Record<string, boolean>>;
  onThinkingToggle?: (messageId: string, open: boolean) => void;
  selectedCitationId: string | null;
  AttachmentCard: ComponentType<AttachmentCardProps>;
  CitationMark: ComponentType<CitationMarkProps>;
  onCitationSelect?: (citationId: string, answerVersionId: string) => void;
  onEdit?: (message: QaUserMessage) => void;
  onDelete?: (message: QaUserMessage) => void;
  onRegenerate?: (message: QaAssistantMessage) => void;
  onFeedback?: (targetType: "answer" | "citation", targetId: string) => void;
  onActivateAnswer?: (answerVersionId: string) => void;
  onCopy?: (message: QaAssistantMessage) => void;
};

const QaMessageViewContext = createContext<QaMessageViewValue | null>(null);

export function QaMessageViewProvider({
  value,
  children,
}: PropsWithChildren<{ value: QaMessageViewValue }>) {
  return <QaMessageViewContext.Provider value={value}>{children}</QaMessageViewContext.Provider>;
}

export function useQaMessageView(): QaMessageViewValue | null {
  return useContext(QaMessageViewContext);
}

/** Reads the authoritative QA message that was bound as assistant-ui custom metadata. */
export function useThreadQaMessage(): QaMessage | null {
  return useAuiState((state) => {
    const custom = state.message.metadata.custom as { qa?: unknown } | undefined;
    const qa = custom?.qa;
    if (qa === null || typeof qa !== "object" || !("messageId" in qa)) return null;
    return qa as QaMessage;
  });
}
