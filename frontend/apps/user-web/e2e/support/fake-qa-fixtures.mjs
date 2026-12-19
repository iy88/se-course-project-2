export const QA_IDS = {
  session: "11111111-1111-4111-8111-111111111111",
  yesterdaySession: "11111111-1111-4111-8111-111111111112",
  earlierSession: "11111111-1111-4111-8111-111111111113",
  course: "aaaaaaaa-aaaa-4aaa-8aaa-000000000001",
  question: "22222222-2222-4222-8222-222222222221",
  answer: "33333333-3333-4333-8333-333333333331",
  question2: "22222222-2222-4222-8222-222222222222",
  answer2: "33333333-3333-4333-8333-333333333332",
  citation: "44444444-4444-4444-8444-444444444441",
  citation2: "44444444-4444-4444-8444-444444444442",
  attachment: "55555555-5555-4555-8555-555555555551",
};

const uuidPattern = /^[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}$/iu;

export function json(route, status, body, headers = {}) {
  return route.fulfill({
    status,
    headers: { "content-type": "application/json", ...headers },
    body: body === undefined ? "" : JSON.stringify(body),
  });
}

export function unknownUsage() {
  return {
    inputTokens: null,
    outputTokens: null,
    cacheHitInputTokens: null,
    inputStatus: "UNKNOWN",
    outputStatus: "UNKNOWN",
    cacheHitStatus: "UNKNOWN",
  };
}

export function knownUsage(input, output, cacheHit) {
  return {
    inputTokens: input,
    outputTokens: output,
    cacheHitInputTokens: cacheHit,
    inputStatus: "KNOWN",
    outputStatus: "KNOWN",
    cacheHitStatus: "KNOWN",
  };
}

export function contextUsage(used = 18000, limit = 120000) {
  return {
    usedInputTokens: used,
    contextLimitTokens: 128000,
    effectiveInputLimitTokens: limit,
    remainingInputTokens: Math.max(0, limit - used),
    maxOutputTokens: 8000,
    countKind: "EXACT",
  };
}

export function citation(id, answerVersionId, overrides = {}) {
  return {
    citationId: id,
    answerVersionId,
    materialId: "66666666-6666-4666-8666-666666666661",
    materialVersionId: "77777777-7777-4777-8777-777777777771",
    materialFileId: "88888888-8888-4888-8888-888888888881",
    titleSnapshot: "信号与系统",
    fileNameSnapshot: "chapter-3.pdf",
    courseTitleSnapshot: "数据结构",
    locators: [{ unitRef: "PAGE/p=3", start: null, end: null }],
    availability: "AVAILABLE",
    ...overrides,
  };
}

export function completedSnapshot(overrides = {}) {
  const now = new Date().toISOString();
  return {
    sessionId: QA_IDS.session,
    origin: {
      type: "COURSE",
      courseId: QA_IDS.course,
      sectionId: null,
      materialVersionId: null,
      titleSnapshots: { courseTitle: "数据结构", sectionTitle: null, materialTitle: null },
    },
    historyRevision: "2",
    throughSeq: "2",
    tailAnswerVersionId: QA_IDS.answer,
    activeGeneration: null,
    archivedAt: null,
    archiveReason: null,
    messages: [
      {
        messageId: QA_IDS.question,
        parentMessageId: null,
        role: "USER",
        text: "解释低通滤波",
        attachments: [],
        createdAt: now,
      },
      {
        messageId: QA_IDS.answer,
        parentMessageId: QA_IDS.question,
        role: "ASSISTANT",
        status: "COMPLETED",
        parts: [
          {
            partId: "99999999-9999-4999-8999-999999999991",
            kind: "REASONING_SUMMARY",
            markdown: "先核对定义。",
            citationIds: [],
          },
          {
            partId: "99999999-9999-4999-8999-999999999992",
            kind: "MATERIAL",
            markdown: "低通滤波保留低频成分，抑制高频噪声。",
            citationIds: [QA_IDS.citation],
          },
        ],
        queryTokenUsage: knownUsage(30, 12, 4),
        createdAt: now,
        endedAt: now,
      },
    ],
    sourceSummaries: [citation(QA_IDS.citation, QA_IDS.answer)],
    contextUsage: contextUsage(),
    siblings: [],
    ...overrides,
  };
}

export function branchSnapshot() {
  const snapshot = completedSnapshot();
  const editedQuestion = QA_IDS.question2;
  const editedAnswer = QA_IDS.answer2;
  return {
    ...snapshot,
    messages: [
      {
        messageId: editedQuestion,
        parentMessageId: null,
        role: "USER",
        text: "解释低通滤波（修改版）",
        attachments: [],
        createdAt: new Date().toISOString(),
      },
      {
        messageId: editedAnswer,
        parentMessageId: editedQuestion,
        role: "ASSISTANT",
        status: "COMPLETED",
        parts: [
          {
            partId: "99999999-9999-4999-8999-999999999993",
            kind: "GENERAL",
            markdown: "修改后的回答：低通滤波用于保留低频信号。",
            citationIds: [],
          },
        ],
        queryTokenUsage: knownUsage(22, 9, 0),
        createdAt: new Date().toISOString(),
        endedAt: new Date().toISOString(),
      },
    ],
    siblings: [
      {
        messageId: editedQuestion,
        siblingIds: [QA_IDS.question, editedQuestion],
        selectedIndex: 1,
        siblingAnswerIds: [QA_IDS.answer, editedAnswer],
      },
    ],
  };
}

export function sseFrame(id, event, data) {
  const lines = [];
  if (id !== null && id !== undefined) lines.push(`id: ${id}`);
  lines.push(`event: ${event}`);
  lines.push(`data: ${JSON.stringify(data)}`);
  return `${lines.join("\n")}\n\n`;
}

export function defaultStream(snapshot) {
  return `${sseFrame(snapshot.throughSeq, "snapshot", snapshot)}${sseFrame(
    null,
    "subscription_closed",
    {},
  )}`;
}

export function isQaUuid(value) {
  return typeof value === "string" && uuidPattern.test(value);
}
