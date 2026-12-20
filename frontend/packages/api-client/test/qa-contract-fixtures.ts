import type {
  AnswerFeedbackActionProps,
  AttachmentCardProps,
  AttachmentPickerProps,
  CitationMarkProps,
  CitationPanelProps,
  MessageRendererProps,
  QaAttachmentView,
  QaCitationView,
  QaComponents,
  QaGenerationRequest,
  QaGenerationCapabilities,
  QaGenerationOptionsControlProps,
  QaGenerationOptionsDraft,
  QaGenerationOptionsSummaryProps,
  QaGenerationOptionsView,
  QaQuotaView,
  QaReadOnlyEvidence,
  QaSessionSnapshot,
  QuotaIndicatorProps,
} from "../src/index.ts";

const attachment: QaAttachmentView = {
  attachmentId: "50000000-0000-4000-8000-000000000001",
  filename: "sample.pdf",
  mediaType: "application/pdf",
  sizeBytes: 1234,
  expiresAt: "2026-12-19T00:00:00Z",
  availability: "AVAILABLE",
};

const citation: QaCitationView = {
  citationId: "60000000-0000-4000-8000-000000000001",
  answerVersionId: "30000000-0000-4000-8000-000000000001",
  materialId: "84000000-0000-4000-8000-000000000001",
  materialVersionId: "85000000-0000-4000-8000-000000000001",
  materialFileId: "86000000-0000-4000-8000-000000000001",
  titleSnapshot: "信号与系统",
  fileNameSnapshot: "chapter-3.pdf",
  locators: [{ unitRef: "PAGE/p=3", start: null, end: null }],
  availability: "AVAILABLE",
};

const quota: QaQuotaView = {
  accountId: "90000000-0000-4000-8000-000000000002",
  quotaMode: "STUDENT_OR_TEACHER",
  costUnit: "CREDIT",
  sevenDay: {
    limit: 100,
    settledCost: 20,
    remainingCost: 80,
    windowStartedAt: "2026-12-19T00:00:00Z",
    windowEndsAt: "2026-12-26T00:00:00Z",
    quotaWindowState: "ACTIVE",
  },
  fiveHour: {
    limit: 20,
    settledCost: 0,
    remainingCost: 20,
    windowStartedAt: null,
    windowEndsAt: null,
    quotaWindowState: "UNSTARTED",
  },
};

export const attachmentPickerProps = {
  sessionId: null,
  disabled: false,
  value: [attachment],
  onChange: (_value: QaAttachmentView[]) => undefined,
  onBusyChange: (_busy: boolean) => undefined,
  ensureSession: async () => "10000000-0000-4000-8000-000000000001",
} satisfies AttachmentPickerProps;

export const attachmentCardProps = {
  sessionId: "10000000-0000-4000-8000-000000000001",
  attachment,
  onOpen: (_attachment: QaAttachmentView) => undefined,
  onRemove: (_attachment: QaAttachmentView) => undefined,
} satisfies AttachmentCardProps;

export const citationMarkProps = {
  citationId: citation.citationId,
  onSelect: (_citationId: string) => undefined,
  label: "1",
} satisfies CitationMarkProps;

export const citationPanelProps = {
  sessionId: "10000000-0000-4000-8000-000000000001",
  answerVersionId: citation.answerVersionId,
  citations: [citation],
  selectedCitationId: citation.citationId,
  onSelect: (_citationId: string) => undefined,
  onClose: () => undefined,
  onFeedback: (_citation: QaCitationView) => undefined,
  onRetry: () => undefined,
} satisfies CitationPanelProps;

export const answerFeedbackProps = {
  targetType: "answer",
  targetId: citation.answerVersionId,
  disabled: false,
  onSubmitted: (_feedbackId: string) => undefined,
  onCancel: () => undefined,
} satisfies AnswerFeedbackActionProps;

export const quotaIndicatorProps = {
  view: quota,
  onRefresh: () => undefined,
  loading: false,
  failed: false,
  admin: false,
} satisfies QuotaIndicatorProps;

export type MessageRendererCompatibility = {
  props: MessageRendererProps;
  submit: QaGenerationRequest;
  snapshot: QaSessionSnapshot;
  evidence: QaReadOnlyEvidence;
};

export type ComponentSlotCompatibility = QaComponents;

const generationOptions: QaGenerationOptionsView = {
  requested: { queryRewriteEnabled: true, thinkingLevel: "OFF" },
  effective: { queryRewriteEnabled: true, thinkingLevel: "OFF" },
  version: "qa-generation-options-v1",
};

const generationCapabilities: QaGenerationCapabilities = {
  queryRewriteEnabledSupported: true,
  queryRewriteEnabledDefault: false,
  supportedThinkingLevels: ["OFF"],
  defaultThinkingLevel: "PROVIDER_DEFAULT",
  optionsVersion: "qa-generation-options-v1",
};

const generationRequestWithOptions: QaGenerationRequest = {
  requestId: "40000000-0000-4000-8000-000000000001",
  operation: "ASK",
  text: "解释低通滤波",
  base: { tailAnswerVersionId: null, historyRevision: "0" },
  options: { queryRewriteEnabled: true, thinkingLevel: "OFF" },
};

export const generationOptionsControlProps = {
  value: { queryRewriteEnabled: true, thinkingLevel: "OFF" },
  capabilities: generationCapabilities,
  disabled: false,
  onChange: (_value: QaGenerationOptionsDraft) => undefined,
} satisfies QaGenerationOptionsControlProps;

export const generationOptionsSummaryProps = {
  options: generationOptions,
  disabled: false,
} satisfies QaGenerationOptionsSummaryProps;

export type QaOptionsWireCompatibility = {
  request: typeof generationRequestWithOptions;
  options: typeof generationOptions;
  capabilities: typeof generationCapabilities;
};
