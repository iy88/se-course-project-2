import type { ComponentType } from "react";
import type {
  AttachmentCardProps,
  AttachmentPickerProps,
  AnswerFeedbackActionProps,
  CitationMarkProps,
  CitationPanelProps,
  QuotaIndicatorProps,
  QaQuotaView,
} from "@project2/api-client";

export type {
  AttachmentCardProps,
  AttachmentPickerProps,
  AnswerFeedbackActionProps,
  CitationMarkProps,
  CitationPanelProps,
  QuotaIndicatorProps,
};

export type QuotaView = QaQuotaView;

export type QaComponents = {
  AttachmentPicker: ComponentType<AttachmentPickerProps>;
  AttachmentCard: ComponentType<AttachmentCardProps>;
  CitationMark: ComponentType<CitationMarkProps>;
  CitationPanel: ComponentType<CitationPanelProps>;
  AnswerFeedbackAction: ComponentType<AnswerFeedbackActionProps>;
  QuotaIndicator: ComponentType<QuotaIndicatorProps>;
};
