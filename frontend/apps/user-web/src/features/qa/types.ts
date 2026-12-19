export type QaOriginType = "DIRECT" | "COURSE" | "SECTION" | "MATERIAL";

export type QaTitleSnapshots = {
  courseTitle?: string | null;
  sectionTitle?: string | null;
  materialTitle?: string | null;
};

export type QaOrigin = {
  type: QaOriginType;
  courseId?: string | null;
  sectionId?: string | null;
  materialVersionId?: string | null;
  titleSnapshots?: QaTitleSnapshots | null;
};

export type QaAttachmentView = {
  attachmentId: string;
  filename: string;
  mediaType: string;
  sizeBytes: number;
  expiresAt: string;
  availability: "AVAILABLE" | "EXPIRED";
};

export type QaPartKind = "REASONING_SUMMARY" | "MATERIAL" | "GENERAL" | "NOTICE";

export type QaPartView = {
  partId: string;
  kind: QaPartKind;
  markdown: string;
  citationIds: string[];
};

export type QaUsageFieldStatus = "PENDING" | "KNOWN" | "PARTIAL" | "UNKNOWN";

export type QaQueryTokenUsage = {
  inputTokens: number | null;
  outputTokens: number | null;
  cacheHitInputTokens: number | null;
  inputStatus: QaUsageFieldStatus;
  outputStatus: QaUsageFieldStatus;
  cacheHitStatus: QaUsageFieldStatus;
};

export type QaCountKind = "EXACT" | "UPPER_BOUND" | "UNAVAILABLE";

export type QaContextUsage = {
  usedInputTokens: number | null;
  contextLimitTokens: number | null;
  effectiveInputLimitTokens?: number | null;
  remainingInputTokens: number | null;
  maxOutputTokens: number | null;
  countKind: QaCountKind;
};

export type QaUserMessage = {
  messageId: string;
  parentMessageId: string | null;
  role: "USER";
  text: string;
  attachments: QaAttachmentView[];
  createdAt: string;
};

export type QaAssistantStatus = "QUEUED" | "RUNNING" | "COMPLETED" | "FAILED";

export type QaAssistantMessage = {
  messageId: string;
  parentMessageId: string | null;
  role: "ASSISTANT";
  status: QaAssistantStatus;
  parts: QaPartView[];
  queryTokenUsage: QaQueryTokenUsage;
  createdAt: string;
  endedAt?: string;
  failureCode?: string;
};

export type QaMessage = QaUserMessage | QaAssistantMessage;

export type QaActiveGeneration = {
  answerVersionId: string;
  state: string;
};

export type QaSiblingNavigation = {
  messageId: string;
  siblingIds: string[];
  selectedIndex: number;
  siblingAnswerIds?: string[];
};

export type QaLocatorView = {
  unitRef: string;
  start?: number | null;
  end?: number | null;
};

export type QaCitationView = {
  citationId: string;
  answerVersionId: string;
  materialId: string;
  materialVersionId: string;
  materialFileId: string;
  titleSnapshot: string;
  fileNameSnapshot: string;
  courseTitleSnapshot?: string | null;
  locators: QaLocatorView[];
  availability: "AVAILABLE" | "UNAVAILABLE" | "UNKNOWN";
};

export type QaSessionSnapshot = {
  sessionId: string;
  origin: QaOrigin;
  historyRevision: string;
  throughSeq: string;
  tailAnswerVersionId: string | null;
  activeGeneration: QaActiveGeneration | null;
  archivedAt: string | null;
  archiveReason: string | null;
  messages: QaMessage[];
  sourceSummaries: QaCitationView[];
  contextUsage: QaContextUsage;
  siblings: QaSiblingNavigation[];
};

export type QaSessionListItem = {
  sessionId: string;
  title: string;
  origin: QaOrigin;
  lastActivityAt: string;
  activeGeneration?: QaActiveGeneration | null;
  archivedAt?: string | null;
};

export type QaSessionPage = {
  items: QaSessionListItem[];
  page: number;
  size: number;
  total: number;
};

export type QaGenerationSync = "CURRENT" | "REFRESH_REQUIRED";

export type QaGenerationAccepted = {
  questionVersionId: string;
  answerVersionId: string;
  historyRevision: string;
  requestId: string;
  sync: QaGenerationSync;
  streamUrl: string;
  snapshot?: QaSessionSnapshot | null;
};

export type QaCreateSessionRequest = {
  origin: QaOriginType;
  courseId?: string;
  sectionId?: string;
  materialVersionId?: string;
};

export type QaGenerationRequest =
  | {
      requestId: string;
      operation: "ASK";
      text?: string;
      attachmentIds?: string[];
      base: { tailAnswerVersionId: string | null; historyRevision: string };
    }
  | {
      requestId: string;
      operation: "EDIT";
      targetMessageId: string;
      text: string;
      attachmentIds?: string[];
    }
  | {
      requestId: string;
      operation: "REGENERATE";
      targetMessageId: string;
    };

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
