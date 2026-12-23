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
  answer2: "30000000-0000-4000-8000-000000000002",
  question2: "20000000-0000-4000-8000-000000000002",
  citation2: "60000000-0000-4000-8000-000000000002",
  citation3: "60000000-0000-4000-8000-000000000003",
  materialVersion2: "85000000-0000-4000-8000-000000000002",
  materialFile2: "86000000-0000-4000-8000-000000000002",
  teacher: "90000000-0000-4000-8000-000000000003",
  attachmentObject: "94000000-0000-4000-8000-000000000001",
  imageObject: "94000000-0000-4000-8000-000000000002",
  derivedObject: "94000000-0000-4000-8000-000000000003",
  materialObject: "94000000-0000-4000-8000-000000000004",
  callPlan: "70000000-0000-4000-8000-000000000002",
  callGeneration: "70000000-0000-4000-8000-000000000003",
  streamAttempt: "70000000-0000-4000-8000-000000000004",
  messageSystem: "95000000-0000-4000-8000-000000000001",
  messageContext: "95000000-0000-4000-8000-000000000003",
  planOutputMessage: "95000000-0000-4000-8000-000000000002",
};

export const now = "2026-12-19T00:00:00Z";
export const later = "2026-12-19T01:00:00Z";

export const knownUsage = {
  inputTokens: 30,
  outputTokens: 12,
  cacheHitInputTokens: 4,
  inputStatus: "KNOWN",
  outputStatus: "KNOWN",
  cacheHitStatus: "KNOWN",
};

export const unknownUsage = {
  inputTokens: null,
  outputTokens: null,
  cacheHitInputTokens: null,
  inputStatus: "UNKNOWN",
  outputStatus: "UNKNOWN",
  cacheHitStatus: "UNKNOWN",
};

export const partialUsage = {
  inputTokens: 30,
  outputTokens: null,
  cacheHitInputTokens: 4,
  inputStatus: "KNOWN",
  outputStatus: "PARTIAL",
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
  version: "qa-generation-options-v2",
};

export const generationOptionsDefault = {
  requested: {
    queryRewriteEnabled: false,
    thinkingLevel: null,
  },
  effective: {
    queryRewriteEnabled: false,
    thinkingLevel: "MEDIUM",
  },
  version: "qa-generation-options-v2",
};

export const generationCapabilities = {
  queryRewriteEnabledSupported: true,
  queryRewriteEnabledDefault: false,
  supportedThinkingLevels: ["OFF", "LOW", "MEDIUM", "HIGH"],
  defaultThinkingLevel: "MEDIUM",
  optionsVersion: "qa-generation-options-v2",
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
  ordinal: 1,
};

export const citationView2 = {
  citationId: ids.citation2,
  answerVersionId: ids.answer,
  materialId: ids.material,
  materialVersionId: ids.materialVersion2,
  materialFileId: ids.materialFile2,
  titleSnapshot: "数字信号处理",
  fileNameSnapshot: "chapter-5.pdf",
  courseTitleSnapshot: "数据结构",
  locators: [{ unitRef: "PAGE/p=7", start: 0, end: 12 }],
  availability: "AVAILABLE",
  ordinal: 2,
};

export const citationView3 = {
  citationId: ids.citation3,
  answerVersionId: ids.answer,
  materialId: ids.material,
  materialVersionId: ids.materialVersion2,
  materialFileId: ids.materialFile2,
  titleSnapshot: "数字信号处理",
  fileNameSnapshot: "chapter-6.pdf",
  courseTitleSnapshot: "数据结构",
  locators: [{ unitRef: "PAGE/p=11", start: 4, end: 20 }],
  availability: "UNKNOWN",
  ordinal: 3,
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
  thinking: "先核对定义。",
  content: "低通滤波保留低频。\n[cite:1]",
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

export const emptyThinkingSnapshot = (() => {
  const copy = structuredClone(snapshot);
  copy.messages[1].thinking = null;
  copy.messages[1].content = "通用说明，无课程资料支持。";
  copy.sourceSummaries = [];
  return copy;
})();

export const archivedSnapshot = {
  ...snapshot,
  archivedAt: later,
  archiveReason: "DEPENDENCY_EXPIRED",
};

export const dependencyArchiveCases = {
  invalidHistoryDependency: {
    status: 409,
    code: "SESSION_ARCHIVED",
    archive: true,
    newMessages: 0,
    newTasks: 0,
    snapshot: archivedSnapshot,
  },
  unknownDependency: { status: 503, archive: false },
  firstInvalidNewAttachment: { rejected: true, archiveUnrelatedHistory: false },
};

export const citationOpenCases = {
  success: { status: 302, cacheControl: "private, no-store", locationFormat: "uri" },
  sourceUnavailable: { status: 409, code: "SOURCE_UNAVAILABLE" },
  visitTargetConflict: { status: 409, code: "VISIT_TARGET_CONFLICT" },
  otherOwnerOrUnknown: { status: 404 },
};

export const attachmentOpenCases = {
  success: { status: 302, cacheControl: "private, no-store", locationFormat: "uri" },
  missing: { status: 410, code: "ATTACHMENT_MISSING" },
  expired: { status: 410, code: "ATTACHMENT_EXPIRED" },
  storageUnknown: { status: 503 },
  otherOwnerOrUnknown: { status: 404 },
};

export const deleteRecoveryCases = {
  pending: { confirmation: "PENDING", businessCommitted: true, duplicateDeleteForbidden: true },
  confirmed: { confirmation: "CONFIRMED", replaySameOperationId: true },
};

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
  generationOptions,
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
  answerText: "低通滤波保留低频。\n[cite:1]",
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
      channel: "CONTENT",
      textAppend: "低通滤波保留低频。",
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
      queryTokenUsage: unknownUsage,
      contextUsage,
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

export const dualChannelStream = {
  answerVersionId: ids.answer,
  events: [
    {
      id: "41",
      event: "sources",
      data: {
        answerVersionId: ids.answer,
        basisChanged: true,
        addedVersionIds: [ids.materialVersion, ids.materialVersion2],
        removedVersionIds: [],
        sourceSummaries: [citationView, citationView2],
      },
    },
    {
      id: "42",
      event: "delta",
      data: {
        answerVersionId: ids.answer,
        channel: "THINKING",
        textAppend: "核对条件。\r\n保留　空格 😀\n",
      },
    },
    {
      id: "43",
      event: "delta",
      data: {
        answerVersionId: ids.answer,
        channel: "CONTENT",
        textAppend: "频谱分解见课程讲义。\n[ci",
      },
    },
    {
      id: "44",
      event: "delta",
      data: { answerVersionId: ids.answer, channel: "THINKING", textAppend: "继续推理。\n" },
    },
    {
      id: "45",
      event: "delta",
      data: {
        answerVersionId: ids.answer,
        channel: "CONTENT",
        textAppend: "te:2]\n\n```text\n[cite:1]\n```\r\n补充说明。",
      },
    },
    {
      id: "46",
      event: "completed",
      data: {
        answerVersionId: ids.answer,
        state: "COMPLETED",
        historyRevision: "3",
        finalCitations: [citationView2],
        queryTokenUsage: knownUsage,
        contextUsage,
      },
    },
  ],
  expect: {
    thinking: "核对条件。\r\n保留　空格 😀\n继续推理。\n",
    content: "频谱分解见课程讲义。\n[cite:2]\n\n```text\n[cite:1]\n```\r\n补充说明。",
    citedOrdinals: [2],
    fencedMarkerIgnored: true,
  },
};

export const crossFrameCitation = {
  answerVersionId: ids.answer,
  frames: ["频谱分解见课程讲义。\n[ci", "te:3]\n\n补充说明。"],
  content: "频谱分解见课程讲义。\n[cite:3]\n\n补充说明。",
  sourceSummaries: [citationView, citationView2, citationView3],
  finalCitations: [citationView3],
  citedOrdinals: [3],
  citedCitationIds: [ids.citation3],
};

export const sparseCitations = {
  answerVersionId: ids.answer,
  content: "结论见第 3 条。\n[cite:3]\n",
  sourceSummaries: [citationView, citationView2, citationView3],
  finalCitations: [citationView3],
  citedOrdinals: [3],
  citedCitationIds: [ids.citation3],
};

export const emptyThinkingStream = {
  answerVersionId: ids.answer,
  snapshot: emptyThinkingSnapshot,
  events: [
    {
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
    {
      id: "42",
      event: "delta",
      data: {
        answerVersionId: ids.answer,
        channel: "CONTENT",
        textAppend: "通用说明，无课程资料支持。",
      },
    },
    {
      id: "43",
      event: "completed",
      data: {
        answerVersionId: ids.answer,
        state: "COMPLETED",
        historyRevision: "3",
        finalCitations: [],
        queryTokenUsage: knownUsage,
        contextUsage,
      },
    },
  ],
  expect: { thinking: null, thinkingDeltaCount: 0, content: "通用说明，无课程资料支持。" },
};

export const failedReplay = {
  answerVersionId: ids.answer,
  snapshot: {
    ...snapshot,
    activeGeneration: null,
    messages: [
      userMessage,
      {
        ...assistantMessage,
        status: "FAILED",
        failureCode: "MODEL_FAILURE",
        thinking: "已提交思考。",
        content: "已提交正文。\n[cite:1]",
        endedAt: later,
      },
    ],
  },
  events: [
    {
      id: "41",
      event: "sources",
      data: {
        answerVersionId: ids.answer,
        basisChanged: false,
        addedVersionIds: [],
        removedVersionIds: [],
        sourceSummaries: [citationView],
      },
    },
    {
      id: "42",
      event: "delta",
      data: { answerVersionId: ids.answer, channel: "THINKING", textAppend: "已提交" },
    },
    {
      id: "43",
      event: "delta",
      data: { answerVersionId: ids.answer, channel: "THINKING", textAppend: "思考。" },
    },
    {
      id: "44",
      event: "delta",
      data: { answerVersionId: ids.answer, channel: "CONTENT", textAppend: "已提交正文。\n[ci" },
    },
    {
      id: "45",
      event: "delta",
      data: { answerVersionId: ids.answer, channel: "CONTENT", textAppend: "te:1]" },
    },
    {
      id: "46",
      event: "failed",
      data: {
        answerVersionId: ids.answer,
        state: "FAILED",
        historyRevision: "2",
        finalCitations: [citationView],
        queryTokenUsage: unknownUsage,
        contextUsage,
        code: "MODEL_FAILURE",
        message: "生成失败",
        retryable: true,
      },
    },
  ],
  duplicate: {
    id: "44",
    event: "delta",
    data: { answerVersionId: ids.answer, channel: "CONTENT", textAppend: "不应重复" },
  },
  expect: {
    thinking: "已提交思考。",
    content: "已提交正文。\n[cite:1]",
    finalCitations: [ids.citation],
    duplicateIgnored: true,
    gapRebuildsSnapshot: true,
    retryable: true,
  },
};

export const lateUsageStream = {
  terminal: sseEvents.completed,
  replacement: {
    id: "44",
    event: "query_usage_updated",
    data: {
      answerVersionId: ids.answer,
      queryTokenUsage: { ...knownUsage, outputTokens: 20 },
    },
  },
  expect: { outputTokens: 20, fullReplacement: true, noDoubleCount: true },
};

export const multiTurnSnapshot = (() => {
  const secondCitation = {
    ...citationView2,
    answerVersionId: ids.answer2,
    ordinal: 1,
  };
  const secondUser = {
    messageId: ids.question2,
    parentMessageId: ids.answer,
    role: "USER",
    text: "它和第 3 条引用有什么关系？",
    attachments: [],
    createdAt: later,
  };
  const secondAssistant = {
    messageId: ids.answer2,
    parentMessageId: ids.question2,
    role: "ASSISTANT",
    status: "COMPLETED",
    thinking: "比较两轮来源。",
    content: "补充材料见第 1 条引用。\n[cite:1]",
    queryTokenUsage: partialUsage,
    generationOptions,
    createdAt: later,
    endedAt: later,
  };
  return {
    sessionId: ids.session,
    origin: snapshot.origin,
    historyRevision: "5",
    throughSeq: "50",
    tailAnswerVersionId: ids.answer2,
    activeGeneration: null,
    archivedAt: null,
    archiveReason: null,
    messages: [userMessage, assistantMessage, secondUser, secondAssistant],
    sourceSummaries: [citationView, secondCitation],
    contextUsage,
    generationOptionsCapabilities: generationCapabilities,
    siblings: [
      {
        messageId: ids.question,
        siblingIds: [ids.question, ids.question2],
        selectedIndex: 0,
        siblingAnswerIds: [ids.answer, ids.answer2],
      },
    ],
  };
})();

export const multiTurnBasis = {
  previousAnswerVersionId: ids.answer,
  answerVersionId: ids.answer2,
  basisChanged: true,
  addedVersionIds: [ids.materialVersion2],
  removedVersionIds: [ids.materialVersion],
  sourceSummaries: [
    {
      ...citationView2,
      answerVersionId: ids.answer2,
      ordinal: 1,
    },
  ],
  finalCitations: [
    {
      ...citationView2,
      answerVersionId: ids.answer2,
      ordinal: 1,
    },
  ],
  modelContext: [
    { role: "USER", content: "解释低通滤波" },
    { role: "ASSISTANT", content: "低通滤波保留低频。\n[cite:1]" },
    { role: "USER", content: "它和第 3 条引用有什么关系？" },
  ],
  excludedFromModelContext: ["THINKING", "QA_PLAN", "NOTICE", "ATTACHMENT_BYTES"],
};

export const objectIdSources = {
  temporaryOriginal: {
    source: "qa_attachment.object_id",
    objectId: ids.attachmentObject,
  },
  temporaryImage: {
    source: "qa_attachment_image.object_id",
    objectId: ids.imageObject,
  },
  directUploadedImage: {
    source: "qa_attachment.object_id",
    objectId: ids.attachmentObject,
  },
  derivedImage: {
    source: "qa_attachment_image.object_id",
    objectId: ids.derivedObject,
  },
  formalMaterialImage: {
    source: "MaterialSourcePorts.EvidenceImage.objectId()",
    objectId: ids.materialObject,
    materialVersionId: ids.materialVersion,
    materialFileId: ids.materialFile,
  },
};

export const callTrace = {
  generationId: ids.answer2,
  streamAttemptId: ids.streamAttempt,
  calls: [
    {
      callId: ids.callPlan,
      stage: "QA_PLAN",
      answerVersionId: ids.answer,
      provider: "dashscope",
      model: "qwen3.8-flash",
      status: "SUCCEEDED",
      orderedInputs: [
        {
          ordinal: 1,
          messageId: ids.messageSystem,
          role: "SYSTEM",
          text: "planning template",
          sourceRefs: [],
        },
        {
          ordinal: 2,
          messageId: ids.question,
          role: "USER",
          text: "解释低通滤波",
          sourceRefs: [
            {
              kind: "ATTACHMENT",
              messageOrdinal: 2,
              contentIndex: 0,
              objectId: ids.attachmentObject,
              mediaType: "application/pdf",
            },
          ],
        },
      ],
      output: {
        messageId: ids.planOutputMessage,
        channel: "CONTENT",
        text: '{"queries":["低通滤波"]}',
      },
    },
    {
      callId: ids.callGeneration,
      stage: "QA_GENERATION",
      answerVersionId: ids.answer,
      provider: "dashscope",
      model: "qwen3.8-flash",
      status: "COMPLETED",
      orderedInputs: [
        {
          ordinal: 1,
          messageId: ids.messageSystem,
          role: "SYSTEM",
          text: "system template",
          sourceRefs: [],
        },
        {
          ordinal: 2,
          messageId: ids.question,
          role: "USER",
          text: "解释低通滤波",
          sourceRefs: [
            {
              kind: "ATTACHMENT",
              messageOrdinal: 2,
              contentIndex: 0,
              objectId: ids.attachmentObject,
              mediaType: "application/pdf",
            },
          ],
        },
        {
          ordinal: 3,
          messageId: ids.messageContext,
          role: "USER",
          text: "evidence: low-pass filter keeps low frequencies",
          sourceRefs: [
            {
              kind: "MATERIAL_IMAGE",
              messageOrdinal: 3,
              contentIndex: 0,
              objectId: ids.materialObject,
              materialVersionId: ids.materialVersion,
              materialFileId: ids.materialFile,
              unitRef: "PAGE/p=3",
            },
          ],
        },
      ],
      output: {
        messageId: ids.answer,
        channels: ["THINKING", "CONTENT"],
      },
    },
  ],
};
