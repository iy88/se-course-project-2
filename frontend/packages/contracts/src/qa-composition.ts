import type { components } from "./generated";
import type { QaGenerationCapabilities, QaGenerationOptionsDraft } from "./qa-options";

type Schemas = components["schemas"];

export type QaOriginType = Schemas["QaOriginType"];
export type QaTitleSnapshots = Schemas["QaTitleSnapshots"];
export type QaOrigin = Schemas["QaOrigin"];
export type QaAttachmentView = Schemas["AttachmentView"];
export type QaUsageFieldStatus = Schemas["QaUsageFieldStatus"];
export type QaQueryTokenUsage = Schemas["QueryTokenUsage"];
export type QaCountKind = Schemas["QaCountKind"];
export type QaContextUsage = Schemas["ContextUsage"];
export type QaUserMessage = Schemas["QaUserMessage"];
export type QaAssistantStatus = Schemas["QaAssistantStatus"];
export type QaAssistantMessage = Schemas["QaAssistantMessage"];
export type QaMessage = Schemas["QaMessage"];
export type QaActiveGeneration = Schemas["QaActiveGeneration"];
export type QaSiblingNavigation = Schemas["QaSiblingNavigation"];
export type QaLocatorView = Schemas["QaLocatorView"];
export type QaCitationView = Schemas["CitationView"];
export type QaSessionSnapshot = Schemas["SessionSnapshot"];
export type QaSessionListItem = Schemas["QaSessionListItem"];
export type QaSessionPage = Schemas["QaSessionPage"];
export type QaGenerationSync = Schemas["QaGenerationSync"];
export type QaGenerationAccepted = Schemas["GenerationAccepted"];
export type QaCreateSessionRequest = Schemas["QaCreateSessionRequest"];
export type QaGenerationRequest = Schemas["GenerationRequest"];
export type QaActivateAnswerRequest = Schemas["QaActivateAnswerRequest"];
export type QaAttachmentUploadRequest = Schemas["QaAttachmentUploadRequest"];
export type QaAttachmentUploadTicket = Schemas["QaAttachmentUploadTicket"];
export type QaReadOnlyEvidence = Schemas["ReadOnlyEvidence"];
export type QaSseEvent = Schemas["QaSseEvent"];
export type QaSseSourcesData = Schemas["QaSseSourcesData"];
export type QaSseDeltaChannel = Schemas["QaSseDeltaChannel"];
export type QaSseDeltaData = Schemas["QaSseDeltaData"];
export type QaSseCompletedData = Schemas["QaSseCompletedData"];
export type QaSseFailedData = Schemas["QaSseFailedData"];
export type QaSseQueryUsageUpdatedData = Schemas["QaSseQueryUsageUpdatedData"];
export type QaQuotaView = Schemas["MyLlmQuotaView"];

export type AttachmentPickerProps = {
  attachmentLimits?: Schemas["QaCapabilities"]["attachmentLimits"];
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

export type AnswerFeedbackTargetType = "answer" | "citation";

export type AnswerFeedbackActionProps = {
  targetType: AnswerFeedbackTargetType;
  targetId: string;
  disabled?: boolean;
  onSubmitted?: (feedbackId: string) => void;
  onCancel?: () => void;
};

export type QuotaIndicatorProps = {
  view: QaQuotaView | null;
  onRefresh?: () => void;
  loading?: boolean;
  failed?: boolean;
  admin?: boolean;
};

export type MessageRendererProps = {
  message: QaMessage;
  readOnly: boolean;
  onCitationSelect?: (citationId: string, answerVersionId: string) => void;
};

export type QaGenerationOptionsControlProps = {
  value: QaGenerationOptionsDraft;
  capabilities?: QaGenerationCapabilities | null;
  disabled?: boolean;
  onChange: (value: QaGenerationOptionsDraft) => void;
};

export type QaComponent<Props> = (props: Props) => unknown;

export type QaComponents = {
  AttachmentPicker: QaComponent<AttachmentPickerProps>;
  AttachmentCard: QaComponent<AttachmentCardProps>;
  CitationMark: QaComponent<CitationMarkProps>;
  CitationPanel: QaComponent<CitationPanelProps>;
  AnswerFeedbackAction: QaComponent<AnswerFeedbackActionProps>;
  QuotaIndicator: QaComponent<QuotaIndicatorProps>;
};
