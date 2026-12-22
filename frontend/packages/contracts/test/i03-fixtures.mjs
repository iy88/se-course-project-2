export const ids = {
  session: "10000000-0000-4000-8000-000000000001",
  question: "20000000-0000-4000-8000-000000000001",
  answer: "30000000-0000-4000-8000-000000000001",
  request: "40000000-0000-4000-8000-000000000001",
  attachment: "50000000-0000-4000-8000-000000000001",
  citation: "60000000-0000-4000-8000-000000000001",
  attempt: "70000000-0000-4000-8000-000000000001",
  upload: "80000000-0000-4000-8000-000000000001",
  part: "81000000-0000-4000-8000-000000000001",
  course: "82000000-0000-4000-8000-000000000001",
  section: "83000000-0000-4000-8000-000000000001",
  material: "84000000-0000-4000-8000-000000000001",
  materialVersion: "85000000-0000-4000-8000-000000000001",
  materialFile: "86000000-0000-4000-8000-000000000001",
  student: "90000000-0000-4000-8000-000000000002",
  admin: "90000000-0000-4000-8000-000000000001",
  feedback: "91000000-0000-4000-8000-000000000001",
  reset: "92000000-0000-4000-8000-000000000001",
};

const now = "2026-12-19T00:00:00Z";
const later = "2026-12-19T01:00:00Z";

export const knownUsage = {
  inputTokens: 30,
  outputTokens: 12,
  cacheHitInputTokens: 4,
  inputStatus: "KNOWN",
  outputStatus: "KNOWN",
  cacheHitStatus: "KNOWN",
};

export const contextUsage = {
  usedInputTokens: 18000,
  contextLimitTokens: 128000,
  effectiveInputLimitTokens: 120000,
  remainingInputTokens: 102000,
  maxOutputTokens: 8000,
  countKind: "UPPER_BOUND",
};

export const generationOptions = {
  requested: {
    queryRewriteEnabled: true,
    thinkingLevel: "OFF",
  },
  effective: {
    queryRewriteEnabled: true,
    thinkingLevel: "OFF",
  },
  version: "qa-generation-options-v1",
};

export const generationOptionsDefault = {
  requested: {
    queryRewriteEnabled: false,
    thinkingLevel: null,
  },
  effective: {
    queryRewriteEnabled: false,
    thinkingLevel: "PROVIDER_DEFAULT",
  },
  version: "qa-generation-options-v1",
};

export const generationCapabilities = {
  queryRewriteEnabledSupported: true,
  queryRewriteEnabledDefault: false,
  supportedThinkingLevels: ["OFF"],
  defaultThinkingLevel: "PROVIDER_DEFAULT",
  optionsVersion: "qa-generation-options-v1",
};

export const attachmentView = {
  attachmentId: ids.attachment,
  filename: "sample.pdf",
  mediaType: "application/pdf",
  sizeBytes: 1234,
  expiresAt: later,
  availability: "AVAILABLE",
};

export const citationView = {
  citationId: ids.citation,
  answerVersionId: ids.answer,
  materialId: ids.material,
  materialVersionId: ids.materialVersion,
  materialFileId: ids.materialFile,
  titleSnapshot: "信号与系统",
  fileNameSnapshot: "chapter-3.pdf",
  courseTitleSnapshot: "数据结构",
  locators: [{ unitRef: "PAGE/p=3", start: null, end: null }],
  availability: "AVAILABLE",
};

const userMessage = {
  messageId: ids.question,
  parentMessageId: null,
  role: "USER",
  text: "解释低通滤波",
  attachments: [attachmentView],
  createdAt: now,
};

const assistantMessage = {
  messageId: ids.answer,
  parentMessageId: ids.question,
  role: "ASSISTANT",
  status: "COMPLETED",
  parts: [
    {
      partId: ids.part,
      kind: "REASONING_SUMMARY",
      markdown: "先核对定义。",
      citationIds: [],
    },
    {
      partId: "81000000-0000-4000-8000-000000000002",
      kind: "MATERIAL",
      markdown: "低通滤波保留低频。",
      citationIds: [ids.citation],
    },
  ],
  queryTokenUsage: knownUsage,
  generationOptions,
  createdAt: now,
  endedAt: now,
};

export const snapshot = {
  sessionId: ids.session,
  origin: {
    type: "COURSE",
    courseId: ids.course,
    sectionId: null,
    materialVersionId: null,
    titleSnapshots: { courseTitle: "数据结构", sectionTitle: null, materialTitle: null },
  },
  historyRevision: "2",
  throughSeq: "42",
  tailAnswerVersionId: ids.answer,
  activeGeneration: null,
  archivedAt: null,
  archiveReason: null,
  messages: [userMessage, assistantMessage],
  sourceSummaries: [citationView],
  contextUsage,
  generationOptionsCapabilities: generationCapabilities,
  siblings: [
    {
      messageId: ids.question,
      siblingIds: [ids.question, "20000000-0000-4000-8000-000000000002"],
      selectedIndex: 0,
      siblingAnswerIds: [ids.answer],
    },
  ],
};

export const snapshotWithRecovery = {
  ...snapshot,
  recoveryOperationId: "93000000-0000-4000-8000-000000000001",
  recoveryConfirmation: "CONFIRMED",
};

export const legacySnapshot = (() => {
  const copy = structuredClone(snapshot);
  delete copy.generationOptionsCapabilities;
  delete copy.messages[1].generationOptions;
  return copy;
})();

export const sessionPage = {
  items: [
    {
      sessionId: ids.session,
      title: "解释低通滤波",
      origin: { type: "DIRECT" },
      lastActivityAt: now,
      activeGeneration: null,
      archivedAt: null,
    },
  ],
  page: 1,
  size: 20,
  total: 1,
};

export const generationAccepted = {
  questionVersionId: ids.question,
  answerVersionId: ids.answer,
  historyRevision: "3",
  requestId: ids.request,
  sync: "CURRENT",
  streamUrl: "/api/v1/qa/sessions/" + ids.session + "/events",
};

export const generationAcceptedWithSnapshot = {
  ...generationAccepted,
  sync: "REFRESH_REQUIRED",
  snapshot,
};

export const generationAcceptedWithOptions = {
  ...generationAccepted,
  generationOptions,
};

export const askRequest = {
  requestId: ids.request,
  operation: "ASK",
  text: "解释低通滤波",
  base: { tailAnswerVersionId: null, historyRevision: "0" },
};

export const askRequestWithOptions = {
  ...askRequest,
  options: { queryRewriteEnabled: true, thinkingLevel: "OFF" },
};

export const editRequestWithOptions = {
  requestId: ids.request,
  operation: "EDIT",
  targetMessageId: ids.question,
  text: "修改问题",
  attachmentIds: [],
  options: { queryRewriteEnabled: true, thinkingLevel: "OFF" },
};

export const regenerateRequestWithOptions = {
  requestId: ids.request,
  operation: "REGENERATE",
  targetMessageId: ids.answer,
  options: { queryRewriteEnabled: false, thinkingLevel: "OFF" },
};

export const uploadRequest = {
  requestId: ids.request,
  filename: "sample.pdf",
  fileSpec: {
    mediaType: "application/pdf",
    sizeBytes: 1234,
    checksumAlgorithm: "SHA256",
    checksum: "synthetic-checksum",
  },
};

export const uploadTicket = {
  uploadId: ids.upload,
  putUrl: "https://oss.example.test/qa-temp/upload?signature=synthetic",
  requiredHeaders: { "Content-Type": "application/pdf" },
  uploadExpiresAt: later,
};

export const activateAnswerRequest = {
  answerVersionId: ids.answer,
  expectedHistoryRevision: "2",
};

export const readOnlyEvidence = {
  contentAuthorized: true,
  evidenceCount: 1,
  questionVersionId: ids.question,
  answerVersionId: ids.answer,
  citationIds: [ids.citation],
  questionText: "解释低通滤波",
  answerText: "低通滤波保留低频。",
  citations: [citationView],
};

export const sseEvents = {
  snapshot: { id: "42", event: "snapshot", data: snapshot },
  path_changed: { id: "43", event: "path_changed", data: snapshot },
  sources: {
    id: "41",
    event: "sources",
    data: {
      answerVersionId: ids.answer,
      basisChanged: false,
      addedVersionIds: [],
      removedVersionIds: [],
      sourceSummaries: [],
    },
  },
  delta: {
    id: "42",
    event: "delta",
    data: {
      answerVersionId: ids.answer,
      partId: ids.part,
      kind: "GENERAL",
      markdownAppend: "低通滤波保留低频。",
      citationIds: [],
    },
  },
  completed: {
    id: "43",
    event: "completed",
    data: {
      answerVersionId: ids.answer,
      state: "COMPLETED",
      historyRevision: "2",
      finalCitations: [citationView],
      queryTokenUsage: knownUsage,
      contextUsage,
    },
  },
  failed: {
    id: "43",
    event: "failed",
    data: {
      answerVersionId: ids.answer,
      state: "FAILED",
      historyRevision: "2",
      finalCitations: [],
      code: "MODEL_FAILURE",
      message: "生成失败",
      retryable: true,
    },
  },
  query_usage_updated: {
    id: "44",
    event: "query_usage_updated",
    data: { answerVersionId: ids.answer, queryTokenUsage: knownUsage },
  },
  session_deleted: { id: "45", event: "session_deleted", data: { sessionId: ids.session } },
  subscription_closed: { event: "subscription_closed", data: {} },
};

export const adminQuotaWindow = {
  limit: 100,
  reservedCost: 5,
  settledCost: 20,
  remainingCost: 75,
  windowStartedAt: now,
  windowEndsAt: later,
  state: "ACTIVE",
};

export const unstartedQuotaWindow = {
  limit: 20,
  reservedCost: 0,
  settledCost: 0,
  remainingCost: 20,
  windowStartedAt: null,
  windowEndsAt: null,
  state: "UNSTARTED",
};

export const rawUsage = {
  inputTokens: 1000,
  outputTokens: null,
  totalTokens: null,
  imageInputs: 0,
  embeddingTokens: 0,
  rerankQueries: 2,
  rerankDocuments: 4,
  attempts: 3,
  unknownUsageAttempts: 1,
};

export const stageUsage = {
  stage: "QA_GENERATION",
  attempts: 1,
  settledCost: 12.5,
  rawUsage,
};

export const modelUsage = {
  modelId: "qwen3.8-flash",
  pricingVersion: "fixture-v1",
  attempts: 2,
  settledCost: 10,
  rawUsage,
};

export const resetReceiptSelected = {
  resetId: ids.reset,
  scope: "SELECTED",
  affectedAccounts: 1,
  globalResetEpoch: 4,
  accountResetEpochs: { [ids.student]: 2 },
  effectiveAt: now,
};

export const resetReceiptAll = {
  resetId: "92000000-0000-4000-8000-000000000002",
  scope: "ALL",
  affectedAccounts: null,
  globalResetEpoch: 5,
  effectiveAt: now,
};

export const accountQuotaDetail = {
  accountId: ids.student,
  quotaMode: "STUDENT_OR_TEACHER",
  policyRevision: 8,
  globalResetEpoch: 4,
  accountResetEpoch: 2,
  rowVersion: 3,
  sevenDay: adminQuotaWindow,
  fiveHour: unstartedQuotaWindow,
  rawUsage,
  usageByStage: [stageUsage],
  usageByModel: [modelUsage],
  debtCost: 0,
  lastConsumedAt: now,
  recentResets: [resetReceiptSelected],
};

export const quotaPolicy = {
  revision: 8,
  sevenDayCostLimit: 100,
  fiveHourCostLimit: 20,
  costUnit: "CREDIT",
  pricingVersion: "fixture-v1",
  globalResetEpoch: 4,
  updatedAt: now,
  updatedBy: { accountId: ids.admin, displayName: "测试管理员" },
  source: "ADMIN",
};

export const policyUpdateRequest = {
  sevenDayCostLimit: 100,
  fiveHourCostLimit: 20,
  pricingVersion: "fixture-v1",
  expectedRevision: 7,
  reason: "调整额度",
};

export const policyUpdateResult = {
  policy: quotaPolicy,
  globalResetEpoch: 4,
  effectiveAt: now,
};

export const resetSelectedRequest = {
  scope: "SELECTED",
  accountIds: [ids.student],
  expectedPolicyRevision: 8,
  reason: "重置测试账号",
};

export const resetAllRequest = {
  scope: "ALL",
  expectedPolicyRevision: 8,
  reason: "全量重置",
  confirmation: "RESET_ALL_USERS",
};

export const adminAccount = {
  accountId: ids.student,
  email: "student@example.test",
  displayName: "示例学生",
  role: "STUDENT",
  teacherQualificationStatus: "NONE",
  accountStatus: "ENABLED",
  accessLevel: "STUDENT",
  hasAvatar: false,
  revision: 1,
  createdAt: now,
  updatedAt: now,
  quotaSummary: {
    quotaMode: "STUDENT_OR_TEACHER",
    quotaState: "ACTIVE",
    sevenDay: adminQuotaWindow,
    fiveHour: unstartedQuotaWindow,
    lastConsumedAt: now,
  },
};

export const modelCallAttempt = {
  callId: ids.attempt,
  provider: "dashscope",
  model: "qwen3.8-flash",
  operation: "GENERATION",
  purpose: "QA_GENERATION",
  startedAt: now,
  outcome: "SUCCEEDED",
  latencyMs: 120,
  inputCount: null,
  dimensions: null,
  tokensIn: 100,
  tokensOut: 50,
  totalTokens: 150,
  providerRequestId: "provider-request-1",
  errorCode: null,
  retryOfCallId: null,
  cacheHitInputTokens: 20,
  sentAt: now,
  endedAt: later,
};

export const modelDailyUsage = {
  bucketFrom: now,
  bucketTo: later,
  prepared: 1,
  calls: 2,
  succeeded: 1,
  failed: 0,
  unknown: 1,
  retried: 1,
  tokensIn: 100,
  tokensOut: 50,
  totalTokens: 150,
  unknownUsage: 1,
  cacheHitInputTokens: 20,
  authorizedUnsentCount: 0,
};

export const modelSummary = {
  prepared: 1,
  calls: 2,
  succeeded: 1,
  failed: 0,
  unknown: 1,
  retried: 1,
  tokensIn: 100,
  tokensOut: 50,
  totalTokens: 150,
  unknownUsage: 1,
  cacheHitInputTokens: 20,
  authorizedUnsentCount: 0,
  byModel: [
    {
      provider: "dashscope",
      model: "qwen3.8-flash",
      prepared: 1,
      calls: 2,
      succeeded: 1,
      failed: 0,
      unknown: 1,
      retried: 1,
      tokensIn: 100,
      tokensOut: 50,
      totalTokens: 150,
      unknownUsage: 1,
      cacheHitInputTokens: 20,
      authorizedUnsentCount: 0,
    },
  ],
  asOf: later,
  daily: [modelDailyUsage],
};

export const learningStatistics = {
  activeStudents: 1,
  courseVisits: 1,
  sectionVisits: 1,
  materialVisits: 1,
  questionCount: 1,
  from: now,
  to: later,
  asOf: later,
  daily: [
    {
      bucketFrom: now,
      bucketTo: later,
      activeStudents: 1,
      courseVisits: 1,
      sectionVisits: 1,
      materialVisits: 1,
      questionCount: 1,
    },
  ],
};

export const feedbackAnswer = {
  targetType: "answer",
  targetId: ids.answer,
  type: "answer_error",
  description: "回答不准确",
};

export const feedbackCitation = {
  targetType: "citation",
  targetId: ids.citation,
  type: "citation_issue",
  description: "引用位置不正确",
};

export const handlerFeedbackDetail = {
  feedbackId: ids.feedback,
  type: "answer_error",
  stage: "pending",
  revision: 1,
  targetType: "answer",
  assignee: null,
  transferReason: null,
  conclusion: null,
  evidenceSummary: { count: 1, versionId: ids.answer },
  targetVersion: ids.answer,
  description: "回答不准确",
  disputes: [],
  canDispute: false,
  evidence: [
    {
      versionId: ids.answer,
      targetType: "answer",
      targetId: ids.answer,
      label: "回答",
      fileId: null,
      relatedMaterials: [],
      questionVersionId: ids.question,
      answerVersionId: ids.answer,
      citationId: null,
      text: "低通滤波保留低频。",
    },
  ],
};
