export type {
  QaOriginType,
  QaTitleSnapshots,
  QaOrigin,
  QaAttachmentView,
  QaPartKind,
  QaPartView,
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
  QaGenerationOptionsRequest,
  QaGenerationOptionsView,
  QaGenerationCapabilities,
  QaQuotaView,
} from "@project2/api-client";

import type { QaPartKind, QaCitationView, QaContextUsage, QaQueryTokenUsage } from "@project2/api-client";

export type QaCreateSessionRequest =
  | { origin: "DIRECT" }
  | { origin: "COURSE"; courseId: string }
  | { origin: "SECTION"; courseId: string; sectionId: string }
  | { origin: "MATERIAL"; materialVersionId: string; courseId?: string };

export type QaStreamEventType =
  | "snapshot"
  | "path_changed"
  | "sources"
  | "delta"
  | "completed"
  | "failed"
  | "query_usage_updated"
  | "session_deleted"
  | "subscription_closed";

export type QaStreamEvent = {
  id: string | null;
  event: string;
  data: unknown;
};

export type QaDeltaEventData = {
  answerVersionId: string;
  partId: string;
  kind: QaPartKind;
  markdownAppend: string;
  citationIds: string[];
};

export type QaTerminalEventData = {
  answerVersionId: string;
  state: "COMPLETED" | "FAILED";
  historyRevision: string;
  finalCitations?: QaCitationView[];
  queryTokenUsage?: QaQueryTokenUsage;
  contextUsage?: QaContextUsage;
  code?: string;
  message?: string;
  retryable?: boolean;
};

export type QaSseStatus = "idle" | "connecting" | "open" | "reconnecting" | "closed";
