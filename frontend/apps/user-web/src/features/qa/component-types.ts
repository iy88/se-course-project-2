import type { components } from "@project2/api-client";
import type { ReactNode } from "react";
import type { QaAttachmentView, QaCitationView } from "./types";

export type QuotaView = components["schemas"]["MyLlmQuotaView"];

export type AttachmentPickerProps = {
  sessionId: string | null;
  disabled: boolean;
  value: QaAttachmentView[];
  onChange: (value: QaAttachmentView[]) => void;
  onBusyChange: (busy: boolean) => void;
  ensureSession?: () => Promise<string>;
};

export type AttachmentCardProps = {
  sessionId?: string | null;
  attachment: QaAttachmentView;
  onOpen?: (attachment: QaAttachmentView) => void;
  onRemove?: (attachment: QaAttachmentView) => void;
};

export type CitationMarkProps = {
  citationId: string;
  onSelect: (citationId: string) => void;
  label?: string;
};

export type CitationPanelProps = {
  sessionId: string | null;
  answerVersionId: string;
  citations: QaCitationView[];
  selectedCitationId: string | null;
  onSelect: (citationId: string) => void;
  onClose: () => void;
  onFeedback?: (citation: QaCitationView) => void;
  onRetry?: () => void;
};

export type AnswerFeedbackActionProps = {
  targetType: "answer" | "citation";
  targetId: string;
  disabled?: boolean;
  onSubmitted?: (feedbackId: string) => void;
  onCancel?: () => void;
};

export type QuotaIndicatorProps = {
  view: QuotaView | null;
  onRefresh?: () => void;
  loading?: boolean;
  failed?: boolean;
  admin?: boolean;
};

export type QaComponents = {
  AttachmentPicker?: (props: AttachmentPickerProps) => ReactNode;
  AttachmentCard?: (props: AttachmentCardProps) => ReactNode;
  CitationMark?: (props: CitationMarkProps) => ReactNode;
  CitationPanel?: (props: CitationPanelProps) => ReactNode;
  AnswerFeedbackAction?: (props: AnswerFeedbackActionProps) => ReactNode;
  QuotaIndicator?: (props: QuotaIndicatorProps) => ReactNode;
};
