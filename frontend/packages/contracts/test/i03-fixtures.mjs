import { ids, later, now } from "./i03-qa-fixtures.mjs";

export * from "./i03-qa-fixtures.mjs";

export const adminQuotaWindow = {
  limit: 100,
  reservedCost: 5,
  settledCost: 20,
  remainingCost: 75,
  windowStartedAt: now,
  windowEndsAt: later,
  quotaWindowState: "ACTIVE",
};

export const unstartedQuotaWindow = {
  limit: 20,
  reservedCost: 0,
  settledCost: 0,
  remainingCost: 20,
  windowStartedAt: null,
  windowEndsAt: null,
  quotaWindowState: "UNSTARTED",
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

export const recentReset = {
  resetId: ids.reset,
  scope: "SELECTED",
  actorId: ids.admin,
  reason: "重置测试账号",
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
  recentResets: [recentReset],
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
  selectedAccounts: [{ accountId: ids.student, expectedAccountResetEpoch: 2 }],
  expectedPolicyRevision: 8,
  expectedGlobalResetEpoch: 4,
  reason: "重置测试账号",
};

export const resetSelectedMultiRequest = {
  scope: "SELECTED",
  selectedAccounts: [
    { accountId: ids.teacher, expectedAccountResetEpoch: 5 },
    { accountId: ids.student, expectedAccountResetEpoch: 2 },
  ],
  expectedPolicyRevision: 8,
  expectedGlobalResetEpoch: 4,
  reason: "教学额度调整",
};

export const resetSelectedCanonicalAccounts = [
  { accountId: ids.student, expectedAccountResetEpoch: 2 },
  { accountId: ids.teacher, expectedAccountResetEpoch: 5 },
];

export const resetAllRequest = {
  scope: "ALL",
  expectedPolicyRevision: 8,
  reason: "全量重置",
  confirmation: "RESET_ALL_USERS",
};

export const quotaResetScenarios = {
  disabledAccountAllowed: {
    request: {
      ...resetSelectedRequest,
      selectedAccounts: [{ accountId: ids.teacher, expectedAccountResetEpoch: 5 }],
    },
    expect: { status: 200, scope: "SELECTED" },
  },
  stalePolicy: {
    request: { ...resetSelectedRequest, expectedPolicyRevision: 7 },
    expect: { status: 409, code: "QUOTA_POLICY_REVISION_CONFLICT" },
  },
  staleGlobalEpoch: {
    request: { ...resetSelectedRequest, expectedGlobalResetEpoch: 3 },
    expect: { status: 409, code: "ACCOUNT_SELECTION_STALE" },
  },
  staleAccountEpoch: {
    request: {
      ...resetSelectedRequest,
      selectedAccounts: [{ accountId: ids.student, expectedAccountResetEpoch: 1 }],
    },
    expect: { status: 409, code: "ACCOUNT_SELECTION_STALE" },
  },
  deletedAccount: {
    request: {
      ...resetSelectedRequest,
      selectedAccounts: [
        { accountId: "90000000-0000-4000-8000-000000000099", expectedAccountResetEpoch: 2 },
      ],
    },
    expect: { status: 409, code: "ACCOUNT_SELECTION_STALE" },
  },
  noLongerApplicable: {
    request: {
      ...resetSelectedRequest,
      selectedAccounts: [{ accountId: ids.admin, expectedAccountResetEpoch: 0 }],
    },
    expect: { status: 409, code: "ACCOUNT_SELECTION_STALE" },
  },
  consumptionOnly: {
    request: resetSelectedMultiRequest,
    expect: { status: 200, rowVersionIgnored: true, wholeBatchAtomic: true },
  },
  roleTransitionAllowed: {
    request: resetSelectedRequest,
    expect: { status: 200, statusChangeDoesNotStaleSelection: true },
  },
  sameKeyReplay: {
    request: resetSelectedMultiRequest,
    expect: { status: 200, sameReceipt: true, noSecondReset: true },
  },
  sameKeyDifferentPayload: {
    request: { ...resetSelectedMultiRequest, reason: "同键异负载" },
    expect: { status: 409, code: "IDEMPOTENCY_CONFLICT" },
  },
  legacyAccountIds: {
    request: {
      scope: "SELECTED",
      accountIds: [ids.student],
      expectedPolicyRevision: 8,
      reason: "旧请求",
    },
    expect: { status: 422, code: "INPUT_INVALID" },
  },
  duplicateAccount: {
    request: {
      ...resetSelectedRequest,
      selectedAccounts: [
        { accountId: ids.student, expectedAccountResetEpoch: 2 },
        { accountId: ids.student, expectedAccountResetEpoch: 2 },
      ],
    },
    expect: { status: 422, code: "INPUT_INVALID" },
  },
  duplicateAccountDifferentEpoch: {
    request: {
      ...resetSelectedRequest,
      selectedAccounts: [
        { accountId: ids.student, expectedAccountResetEpoch: 2 },
        { accountId: ids.student, expectedAccountResetEpoch: 3 },
      ],
    },
    expect: { status: 422, code: "INPUT_INVALID", serverValidation: true },
  },
  missingEpoch: {
    request: {
      ...resetSelectedRequest,
      selectedAccounts: [{ accountId: ids.student }],
    },
    expect: { status: 422, code: "INPUT_INVALID" },
  },
  emptySelection: {
    request: { ...resetSelectedRequest, selectedAccounts: [] },
    expect: { status: 422, code: "INPUT_INVALID" },
  },
  tooManyAccounts: {
    request: {
      ...resetSelectedRequest,
      selectedAccounts: Array.from({ length: 101 }, (_, index) => ({
        accountId: "00000000-0000-4000-8000-" + String(index + 1).padStart(12, "0"),
        expectedAccountResetEpoch: 0,
      })),
    },
    expect: { status: 422, code: "INPUT_INVALID" },
  },
};

export const quotaResetFingerprint = {
  canonical: {
    scope: "SELECTED",
    selectedAccounts: resetSelectedCanonicalAccounts,
    expectedPolicyRevision: 8,
    expectedGlobalResetEpoch: 4,
    reason: "教学额度调整",
  },
  reorderedSame: resetSelectedMultiRequest,
  changedAccountEpoch: {
    ...resetSelectedMultiRequest,
    selectedAccounts: [
      { accountId: ids.teacher, expectedAccountResetEpoch: 6 },
      { accountId: ids.student, expectedAccountResetEpoch: 2 },
    ],
  },
  changedPolicy: { ...resetSelectedMultiRequest, expectedPolicyRevision: 9 },
  changedGlobal: { ...resetSelectedMultiRequest, expectedGlobalResetEpoch: 5 },
  changedReason: { ...resetSelectedMultiRequest, reason: "另一个原因" },
};

export const quotaSelectionBaseline = {
  policyRevision: quotaPolicy.revision,
  globalResetEpoch: quotaPolicy.globalResetEpoch,
  selectedAccounts: [
    { accountId: ids.student, expectedAccountResetEpoch: accountQuotaDetail.accountResetEpoch },
    { accountId: ids.teacher, expectedAccountResetEpoch: 5 },
  ],
  refreshRule:
    "refresh after conflict must show fresh epochs and require explicit new confirmation",
};

export const modelTaskStatus = {
  state: "PARTIAL_FAILED",
  total: 3,
  succeeded: 2,
  failed: 1,
  remaining: 0,
  nextRetryAt: null,
  failureCode: "MODEL_FAILURE",
};

export const modelTaskStates = [
  "QUEUED",
  "RUNNING",
  "RETRY_WAIT",
  "SUCCEEDED",
  "PARTIAL_FAILED",
  "FAILED",
  "CANCELLED",
];

export const sseConnectionLimit = {
  status: 429,
  code: "QA_SSE_CONNECTION_LIMITED",
  retryAfterSeconds: 5,
  lastEventId: "41",
  expect: { hasId: false, privatePayloadExcluded: true },
};

export const contractErrors = [
  { name: "qa-reused", status: 409, code: "REQUEST_ID_REUSED" },
  { name: "qa-busy", status: 409, code: "GENERATION_IN_PROGRESS" },
  { name: "qa-archived", status: 409, code: "SESSION_ARCHIVED" },
  { name: "qa-history-changed", status: 409, code: "HISTORY_CHANGED" },
  { name: "qa-context-limit", status: 422, code: "QA_CONTEXT_LIMIT_EXCEEDED" },
  { name: "qa-context-unavailable", status: 503, code: "QA_CONTEXT_COUNT_UNAVAILABLE" },
  { name: "qa-model-option-unsupported", status: 422, code: "QA_MODEL_OPTION_UNSUPPORTED" },
  { name: "qa-budget-exceeded", status: 429, code: "MODEL_BUDGET_EXCEEDED" },
  { name: "qa-budget-concurrency", status: 429, code: "MODEL_BUDGET_CONCURRENCY_LIMITED" },
  { name: "qa-attachment-expired", status: 410, code: "ATTACHMENT_EXPIRED" },
  { name: "qa-attachment-unknown", status: 503, code: null },
  { name: "qa-citation-source-unavailable", status: 409, code: "SOURCE_UNAVAILABLE" },
  { name: "qa-citation-visit-conflict", status: 409, code: "VISIT_TARGET_CONFLICT" },
  { name: "qa-sse-connection-limited", status: 429, code: "QA_SSE_CONNECTION_LIMITED" },
  { name: "quota-policy-conflict", status: 409, code: "QUOTA_POLICY_REVISION_CONFLICT" },
  { name: "quota-selection-stale", status: 409, code: "ACCOUNT_SELECTION_STALE" },
  { name: "quota-limit-invalid", status: 422, code: "QUOTA_LIMIT_INVALID" },
  { name: "quota-confirmation-required", status: 422, code: "QUOTA_RESET_CONFIRMATION_REQUIRED" },
  { name: "quota-input-invalid", status: 422, code: "INPUT_INVALID" },
  { name: "quota-idempotency-conflict", status: 409, code: "IDEMPOTENCY_CONFLICT" },
];

export const citationMarkerCases = {
  valid: [
    { name: "single", content: "结论。\n[cite:1]\n", expected: [1] },
    { name: "multiple", content: "结论。\n[cite:1,3]\n", expected: [1, 3] },
    { name: "crlf-spaces", content: "结论。\r\n  [cite:2]  \r\n", expected: [2] },
  ],
  invalid: [
    { name: "fenced", content: "```text\n[cite:1]\n```\n正文。", expected: [] },
    { name: "tilde-fenced", content: "~~~\n[cite:1]\n~~~\n", expected: [] },
    { name: "inline", content: "行内示例 [cite:1] 不激活。", expected: [] },
    { name: "zero", content: "\n[cite:0]\n", expected: [] },
    { name: "leading-zero", content: "\n[cite:01]\n", expected: [] },
    { name: "negative", content: "\n[cite:-1]\n", expected: [] },
    { name: "trailing-comma", content: "\n[cite:1,]\n", expected: [] },
    { name: "empty", content: "\n[cite:]\n", expected: [] },
    { name: "blockquote", content: "> [cite:1]\n", expected: [] },
    { name: "forged-extra", content: "[cite:1] 伪造链接", expected: [] },
  ],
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
    policyRevision: 8,
    globalResetEpoch: 4,
    accountResetEpoch: 2,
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
      text: "低通滤波保留低频。\n[cite:1]",
    },
  ],
};
