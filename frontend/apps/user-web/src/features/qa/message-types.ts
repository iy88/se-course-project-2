import type { ComponentType } from "react";
import type { AttachmentCardProps, CitationMarkProps } from "./component-types";
import type {
  QaAssistantMessage,
  QaAttachmentView,
  QaCitationView,
  QaMessage,
  QaSiblingNavigation,
  QaUserMessage,
} from "./types";

export type MessageRendererProps = {
  sessionId: string | null;
  message: QaMessage;
  readOnly?: boolean;
  busy?: boolean;
  archived?: boolean;
  siblings?: QaSiblingNavigation;
  answerNotice?: { message?: string; retryable?: boolean };
  citations: readonly QaCitationView[];
  onCitationSelect?: (citationId: string, answerVersionId: string) => void;
  onEdit?: (message: QaUserMessage) => void;
  onDelete?: (message: QaUserMessage) => void;
  onRegenerate?: (message: QaAssistantMessage) => void;
  onFeedback?: (targetType: "answer" | "citation", targetId: string) => void;
  onActivateAnswer?: (answerVersionId: string) => void;
  onCopy?: (message: QaAssistantMessage) => void;
  onOpenAttachment?: (attachment: QaAttachmentView) => void;
  components?: {
    AttachmentCard?: ComponentType<AttachmentCardProps>;
    CitationMark?: ComponentType<CitationMarkProps>;
  };
};
