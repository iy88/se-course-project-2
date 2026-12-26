export type {
  QaOriginType,
  QaTitleSnapshots,
  QaOrigin,
  QaAttachmentView,
  QaUsageFieldStatus,
  QaQueryTokenUsage,
  QaCountKind,
  QaContextUsage,
  QaUserMessage,
  QaAssistantStatus,
  QaAssistantMessage,
  QaMessage,
  QaActiveGeneration,
  QaSiblingNavigation,
  QaLocatorView,
  QaCitationView,
  QaSessionSnapshot,
  QaSessionListItem,
  QaSessionPage,
  QaGenerationSync,
  QaGenerationAccepted,
  QaGenerationRequest,
  QaCreateSessionRequest,
  QaGenerationOptionsRequest,
  QaGenerationOptionsView,
  QaGenerationCapabilities,
  QaQuotaView,
  QaSseEvent,
  QaSseSourcesData,
  QaSseDeltaChannel,
  QaSseDeltaData,
  QaSseCompletedData,
  QaSseFailedData,
  QaSseQueryUsageUpdatedData,
} from "@project2/api-client";

import type { QaCitationView, QaContextUsage, QaQueryTokenUsage } from "@project2/api-client";

export type QaStreamEvent = {
  id: string | null;
  event: string;
  data: unknown;
};

export type QaDeltaEventData = {
  answerVersionId: string;
  channel: "THINKING" | "CONTENT";
  textAppend: string;
};

export type QaSourcesEventData = {
  answerVersionId: string;
  hasCourseEvidence?: boolean;
  basisChanged: boolean;
  addedVersionIds: string[];
  removedVersionIds: string[];
  sourceSummaries: QaCitationView[];
};

export type QaTerminalEventData = {
  answerVersionId: string;
  state: "COMPLETED" | "FAILED";
  historyRevision: string;
  finalCitations: QaCitationView[];
  queryTokenUsage?: QaQueryTokenUsage;
  contextUsage?: QaContextUsage;
  code?: string;
  message?: string;
  retryable?: boolean;
};

export type QaSseStatus = "idle" | "connecting" | "open" | "reconnecting" | "closed";
