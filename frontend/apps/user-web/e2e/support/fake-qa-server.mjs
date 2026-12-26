import { randomUUID } from "node:crypto";
import {
  QA_IDS,
  branchSnapshot,
  completedSnapshot,
  json,
  unknownUsage,
  knownUsage,
} from "./fake-qa-fixtures.mjs";

const ROUTES = [
  ["GET", /^\/api\/v1\/qa\/capabilities$/u, "capabilities"],
  ["GET", /^\/api\/v1\/qa\/sessions$/u, "listSessions"],
  ["POST", /^\/api\/v1\/qa\/sessions$/u, "createSession"],
  ["GET", /^\/api\/v1\/qa\/sessions\/([^/]+)\/events$/u, "streamEvents"],
  ["POST", /^\/api\/v1\/qa\/sessions\/([^/]+)\/generations$/u, "generation"],
  ["PUT", /^\/api\/v1\/qa\/sessions\/([^/]+)\/active-answer$/u, "activeAnswer"],
  ["DELETE", /^\/api\/v1\/qa\/sessions\/([^/]+)\/messages\/([^/]+)$/u, "deleteMessage"],
  ["POST", /^\/api\/v1\/qa\/sessions\/([^/]+)\/attachments\/uploads$/u, "beginUpload"],
  [
    "POST",
    /^\/api\/v1\/qa\/sessions\/([^/]+)\/attachments\/uploads\/([^/]+)\/confirm$/u,
    "confirmUpload",
  ],
  ["GET", /^\/api\/v1\/qa\/sessions\/([^/]+)\/attachments\/([^/]+)\/open$/u, "openAttachment"],
  [
    "GET",
    /^\/api\/v1\/qa\/sessions\/([^/]+)\/answers\/([^/]+)\/citations\/([^/]+)\/open$/u,
    "openCitation",
  ],
  ["GET", /^\/api\/v1\/qa\/sessions\/([^/]+)$/u, "getSession"],
  ["DELETE", /^\/api\/v1\/qa\/sessions\/([^/]+)$/u, "deleteSession"],
];

function shanghaiNoonDaysAgo(days) {
  const shanghaiNow = new Date(Date.now() + 8 * 60 * 60 * 1000);
  return new Date(
    Date.UTC(
      shanghaiNow.getUTCFullYear(),
      shanghaiNow.getUTCMonth(),
      shanghaiNow.getUTCDate() - days,
      4,
    ),
  );
}

function firstQuestionText(snapshot) {
  const first = snapshot.messages.find((message) => message.role === "USER");
  if (!first) return null;
  if (first.text && first.text.trim() !== "") return first.text.trim().slice(0, 60);
  const attachment = first.attachments?.[0];
  return attachment ? attachment.filename.slice(0, 60) : null;
}

class QaFakeServer {
  constructor() {
    const now = new Date();
    this.state = {
      sessions: new Map(),
      attachments: new Map(),
      uploads: new Map(),
      attachmentExpiryByFilename: new Map(),
      requests: [],
      streams: new Map(),
      streamConnections: new Map(),
      failNextGeneration: null,
      failNextUpload: false,
      failNextPut: null,
      failNextConfirm: null,
      uploadGate: null,
      uploadByRequest: new Map(),
      confirmRequests: [],
      putRequests: [],
      getSessionGate: null,
      answerSwitch: {},
      historicalSnapshot: {},
      deletedSessions: new Set(),
      deleteSessionFailure: null,
      deleteMessageFailure: null,
    };
    this.seedDefaultSessions(now);
  }

  seedDefaultSessions(now) {
    const yesterday = shanghaiNoonDaysAgo(1);
    const earlier = shanghaiNoonDaysAgo(6);
    this.seedSession(completedSnapshot(), {
      title: "解释低通滤波",
      lastActivityAt: now.toISOString(),
    });
    this.seedSession(
      completedSnapshot({
        sessionId: QA_IDS.yesterdaySession,
        origin: { type: "DIRECT" },
        messages: [
          {
            messageId: QA_IDS.question,
            parentMessageId: null,
            role: "USER",
            text: "昨天的提问",
            attachments: [],
            createdAt: yesterday.toISOString(),
          },
        ],
        tailAnswerVersionId: null,
        activeGeneration: null,
        sourceSummaries: [],
        historyRevision: "1",
        throughSeq: "1",
      }),
      {
        title: "昨天的提问",
        lastActivityAt: yesterday.toISOString(),
      },
    );
    this.seedSession(
      completedSnapshot({
        sessionId: QA_IDS.earlierSession,
        origin: { type: "DIRECT" },
        messages: [
          {
            messageId: QA_IDS.question,
            parentMessageId: null,
            role: "USER",
            text: "更早的提问",
            attachments: [],
            createdAt: earlier.toISOString(),
          },
        ],
        tailAnswerVersionId: null,
        activeGeneration: null,
        sourceSummaries: [],
        historyRevision: "1",
        throughSeq: "1",
      }),
      {
        title: "更早的提问",
        lastActivityAt: earlier.toISOString(),
      },
    );
  }

  seedSession(snapshot, { title, lastActivityAt } = {}) {
    this.state.sessions.set(snapshot.sessionId, {
      snapshot,
      title: title ?? firstQuestionText(snapshot) ?? "新会话",
      lastActivityAt: lastActivityAt ?? new Date().toISOString(),
    });
  }

  listItems() {
    return [...this.state.sessions.values()]
      .filter((entry) => entry.snapshot.messages.some((message) => message.role === "USER"))
      .sort((left, right) => {
        const byTime = right.lastActivityAt.localeCompare(left.lastActivityAt);
        return byTime !== 0
          ? byTime
          : right.snapshot.sessionId.localeCompare(left.snapshot.sessionId);
      })
      .map((entry) => ({
        sessionId: entry.snapshot.sessionId,
        title: entry.title,
        origin: entry.snapshot.origin,
        lastActivityAt: entry.lastActivityAt,
        activeGeneration: entry.snapshot.activeGeneration,
        archivedAt: entry.snapshot.archivedAt,
      }));
  }

  findSession(sessionId) {
    return this.state.sessions.get(sessionId) ?? null;
  }

  record(request, extra = {}) {
    const url = new URL(request.url());
    this.state.requests.push({
      method: request.method(),
      pathname: url.pathname,
      query: Object.fromEntries(url.searchParams.entries()),
      headers: request.headers(),
      ...extra,
    });
  }

  attachmentsFor(ids) {
    const list = [];
    for (const id of ids ?? []) {
      const attachment = this.state.attachments.get(id);
      if (attachment) list.push(attachment);
    }
    return list;
  }

  async attach(page) {
    const context = page.context();
    await context.route("**/api/v1/qa/**", async (route, request) => {
      try {
        await this.dispatch(route, request);
      } catch (failure) {
        await json(route, 500, {
          code: "INTERNAL_ERROR",
          message: failure instanceof Error ? failure.message : "测试替身异常。",
        });
      }
    });
    await page.route("**/upload/**", async (route, request) => {
      this.record(request);
      const cors = {
        "access-control-allow-origin": "*",
        "access-control-allow-methods": "PUT, GET, OPTIONS",
        "access-control-allow-headers": "*",
      };
      if (request.method() === "OPTIONS") {
        return route.fulfill({ status: 204, headers: cors });
      }
      const uploadId = new URL(request.url()).pathname.split("/").pop();
      this.state.putRequests.push({ uploadId, method: request.method() });
      if (this.state.uploadGate) await this.state.uploadGate.promise;
      if (this.state.failNextPut) {
        const failure = this.state.failNextPut;
        this.state.failNextPut = null;
        return route.fulfill({
          status: failure.status,
          headers: { ...cors, "content-type": "application/xml" },
          body: `<Error><Code>${failure.code ?? "SimulatedPutFailure"}</Code></Error>`,
        });
      }
      const upload = this.state.uploads.get(uploadId);
      if (upload) {
        upload.putSucceeded = true;
        upload.content = request.postDataBuffer();
      }
      return route.fulfill({ status: 200, headers: cors, body: "" });
    });
    await page.route("**/api/v1/feedbacks", async (route, request) => {
      if (request.method() !== "POST") return json(route, 404, { code: "NOT_FOUND" });
      this.record(request, { body: request.postDataJSON() });
      return json(route, 201, { feedbackId: "f0000000-0000-4000-8000-000000000001" });
    });
  }

  async dispatch(route, request) {
    const url = new URL(request.url());
    const method = request.method();
    const path = url.pathname;
    let body = null;
    if (["POST", "PUT", "PATCH"].includes(method)) {
      try {
        body = request.postDataJSON();
      } catch {
        body = null;
      }
    }
    for (const [allowedMethod, pattern, handler] of ROUTES) {
      const match = pattern.exec(path);
      if (!match || method !== allowedMethod) continue;
      if (handler === "streamEvents") {
        return this.streamEvents({ route, request, match });
      }
      this.record(request, { body });
      return this[handler]({ route, request, url, match, body });
    }
    return json(route, 404, { code: "QA_NOT_FOUND", message: "对象不存在或不可见。" });
  }

  capabilities({ route }) {
    return json(route, 200, {
      generationOptionsCapabilities: {
        queryRewriteEnabledSupported: true,
        queryRewriteEnabledDefault: false,
        supportedThinkingLevels: ["OFF", "LOW", "MEDIUM", "HIGH"],
        defaultThinkingLevel: "MEDIUM",
        optionsVersion: "qa-generation-options-v2",
      },
      configVersion: "a".repeat(64),
      attachmentLimits: { maxCount: 20, maxBytes: 104857600 },
    });
  }

  listSessions({ route, url }) {
    const page = Number(url.searchParams.get("page") ?? "1");
    const size = Number(url.searchParams.get("size") ?? "20");
    const all = this.listItems();
    const start = (page - 1) * size;
    return json(route, 200, {
      items: all.slice(start, start + size),
      page,
      size,
      total: all.length,
    });
  }

  createSession({ route, body }) {
    const sessionId = randomUUID();
    const origin = {
      type: body?.origin ?? "DIRECT",
      ...(body?.courseId ? { courseId: body.courseId } : {}),
      ...(body?.sectionId ? { sectionId: body.sectionId } : {}),
      ...(body?.materialVersionId ? { materialVersionId: body.materialVersionId } : {}),
      titleSnapshots:
        body?.origin === "DIRECT" ? {} : { courseTitle: "数据结构", materialTitle: "示例资料" },
    };
    const snapshot = completedSnapshot({
      sessionId,
      origin,
      historyRevision: "0",
      throughSeq: "0",
      tailAnswerVersionId: null,
      activeGeneration: null,
      messages: [],
      sourceSummaries: [],
      siblings: [],
    });
    this.seedSession(snapshot, { title: "新会话", lastActivityAt: new Date().toISOString() });
    return json(route, 201, snapshot);
  }

  async getSession({ route, url, match }) {
    const sessionId = match[1];
    const entry = this.findSession(sessionId);
    if (this.state.getSessionGate) {
      await this.state.getSessionGate.promise;
    }
    if (!entry || this.state.deletedSessions.has(sessionId)) {
      return json(route, 404, { code: "QA_NOT_FOUND", message: "会话不存在或不可见。" });
    }
    const viewAnswer = url.searchParams.get("answerVersionId");
    if (viewAnswer && this.state.historicalSnapshot[viewAnswer]) {
      return json(route, 200, this.state.historicalSnapshot[viewAnswer]);
    }
    const { snapshot } = entry;
    const end = viewAnswer
      ? snapshot.messages.findIndex((m) => m.messageId === viewAnswer) + 1
      : snapshot.messages.length;
    if (viewAnswer && !end) return json(route, 404, { code: "QA_NOT_FOUND" });
    const messages = snapshot.messages.slice(Math.max(0, end - 40), end);
    const ids = new Set(messages.map((m) => m.messageId));
    return json(route, 200, {
      ...snapshot,
      tailAnswerVersionId: viewAnswer ?? snapshot.tailAnswerVersionId,
      messages,
      sourceSummaries: snapshot.sourceSummaries.filter((item) => ids.has(item.answerVersionId)),
      siblings: snapshot.siblings.filter((item) => ids.has(item.messageId)),
    });
  }

  deleteSession({ route, match }) {
    const sessionId = match[1];
    if (this.state.deleteSessionFailure) {
      const failure = this.state.deleteSessionFailure;
      this.state.deleteSessionFailure = null;
      return json(route, failure.status, failure);
    }
    const entry = this.findSession(sessionId);
    if (!entry || this.state.deletedSessions.has(sessionId)) {
      return json(route, 404, { code: "QA_NOT_FOUND", message: "对象不存在或不可见。" });
    }
    this.state.deletedSessions.add(sessionId);
    return route.fulfill({
      status: 204,
      headers: {
        "x-recovery-operation-id": randomUUID(),
        "x-recovery-confirmation": "CONFIRMED",
      },
    });
  }

  async streamEvents({ route, request, match }) {
    const sessionId = match[1];
    const entry = this.findSession(sessionId);
    if (!entry || this.state.deletedSessions.has(sessionId)) {
      return json(route, 404, { code: "QA_NOT_FOUND", message: "会话不存在或不可见。" });
    }
    const connection = (this.state.streamConnections.get(sessionId) ?? 0) + 1;
    this.state.streamConnections.set(sessionId, connection);
    const lastEventId = request.headers()["last-event-id"] ?? null;
    this.record(request, { connection, lastEventId });
    const custom = this.state.streams.get(sessionId);
    if (!custom) {
      await new Promise(() => {});
      return;
    }
    const body = await custom({
      connection,
      lastEventId,
      snapshot: entry.snapshot,
      state: this.state,
    });
    return route.fulfill({
      status: 200,
      headers: { "content-type": "text/event-stream", "cache-control": "no-store" },
      body,
    });
  }

  generation({ route, match, body }) {
    const sessionId = match[1];
    const entry = this.findSession(sessionId);
    if (!entry || this.state.deletedSessions.has(sessionId)) {
      return json(route, 404, { code: "QA_NOT_FOUND", message: "会话不存在或不可见。" });
    }
    if (this.state.failNextGeneration) {
      const failure = this.state.failNextGeneration;
      this.state.failNextGeneration = null;
      return json(route, failure.status, {
        code: failure.code,
        message: failure.message,
        ...(failure.details ? { details: failure.details } : {}),
      });
    }
    if (body.operation === "ASK") return this.acceptAsk(route, entry, sessionId, body);
    if (body.operation === "EDIT") return this.acceptEdit(route, entry, sessionId, body);
    if (body.operation === "REGENERATE") {
      return this.acceptRegenerate(route, entry, sessionId, body);
    }
    return json(route, 422, { code: "INVALID_REQUEST", message: "不支持的操作。" });
  }

  acceptAsk(route, entry, sessionId, body) {
    const snapshot = entry.snapshot;
    const timestamp = new Date().toISOString();
    const questionId = randomUUID();
    const answerId = randomUUID();
    const userMessage = {
      messageId: questionId,
      parentMessageId: snapshot.tailAnswerVersionId ?? null,
      role: "USER",
      text: body.text ?? "",
      attachments: this.attachmentsFor(body.attachmentIds),
      createdAt: timestamp,
    };
    const answerMessage = {
      messageId: answerId,
      parentMessageId: questionId,
      role: "ASSISTANT",
      status: "QUEUED",
      thinking: null,
      content: "",
      queryTokenUsage: unknownUsage(),
      createdAt: timestamp,
    };
    entry.snapshot = {
      ...snapshot,
      messages: [...snapshot.messages, userMessage, answerMessage],
      historyRevision: String(Number(snapshot.historyRevision) + 1),
      throughSeq: String(Number(snapshot.throughSeq) + 1),
      tailAnswerVersionId: answerId,
      activeGeneration: { answerVersionId: answerId, state: "QUEUED" },
    };
    entry.title =
      body.text && body.text.trim() !== ""
        ? body.text.trim().slice(0, 60)
        : userMessage.attachments[0]?.filename.slice(0, 60) || "新会话";
    entry.lastActivityAt = timestamp;
    const sync =
      body.base?.tailAnswerVersionId === snapshot.tailAnswerVersionId &&
      body.base?.historyRevision === snapshot.historyRevision
        ? "CURRENT"
        : "REFRESH_REQUIRED";
    return json(route, 202, {
      questionVersionId: questionId,
      answerVersionId: answerId,
      historyRevision: entry.snapshot.historyRevision,
      requestId: body.requestId,
      sync,
      streamUrl: `/api/v1/qa/sessions/${sessionId}/events`,
      ...(sync === "REFRESH_REQUIRED" ? { snapshot: entry.snapshot } : {}),
    });
  }

  acceptEdit(route, entry, sessionId, body) {
    const snapshot = entry.snapshot;
    const timestamp = new Date().toISOString();
    const targetIndex = snapshot.messages.findIndex(
      (message) => message.role === "USER" && message.messageId === body.targetMessageId,
    );
    if (targetIndex < 0) {
      return json(route, 404, { code: "QA_NOT_FOUND", message: "对象不存在或不可见。" });
    }
    const target = snapshot.messages[targetIndex];
    const questionId = randomUUID();
    const answerId = randomUUID();
    const prefix = snapshot.messages.slice(0, targetIndex);
    const edited = {
      messageId: questionId,
      parentMessageId: target.parentMessageId ?? null,
      role: "USER",
      text: body.text ?? "",
      attachments:
        body.attachmentIds === undefined
          ? (target.attachments ?? [])
          : this.attachmentsFor(body.attachmentIds),
      createdAt: timestamp,
    };
    const answer = {
      messageId: answerId,
      parentMessageId: questionId,
      role: "ASSISTANT",
      status: "COMPLETED",
      thinking: null,
      content: "修改后的回答：低通滤波用于保留低频信号。",
      queryTokenUsage: knownUsage(20, 8, 0),
      createdAt: timestamp,
      endedAt: timestamp,
    };
    const siblings = this.questionSiblings(snapshot, targetIndex, target, questionId, answerId);
    entry.snapshot = {
      ...snapshot,
      messages: [...prefix, edited, answer],
      historyRevision: String(Number(snapshot.historyRevision) + 1),
      throughSeq: String(Number(snapshot.throughSeq) + 1),
      tailAnswerVersionId: answerId,
      activeGeneration: null,
      siblings: [
        ...(snapshot.siblings ?? []).filter(
          (item) => item.messageId !== target.messageId && item.messageId !== questionId,
        ),
        siblings,
      ],
    };
    entry.lastActivityAt = timestamp;
    return json(route, 202, {
      questionVersionId: questionId,
      answerVersionId: answerId,
      historyRevision: entry.snapshot.historyRevision,
      requestId: body.requestId,
      sync: "CURRENT",
      streamUrl: `/api/v1/qa/sessions/${sessionId}/events`,
      snapshot: entry.snapshot,
    });
  }

  questionSiblings(snapshot, targetIndex, target, questionId, answerId) {
    const existing = snapshot.siblings?.find((item) => item.messageId === target.messageId);
    const existingAnswers =
      existing?.siblingAnswerIds ??
      [
        snapshot.messages.slice(targetIndex + 1).find((message) => message.role === "ASSISTANT")
          ?.messageId,
      ].filter(Boolean);
    const siblingIds = [...(existing?.siblingIds ?? [target.messageId]), questionId];
    return {
      messageId: questionId,
      siblingIds,
      selectedIndex: siblingIds.length - 1,
      siblingAnswerIds: [...existingAnswers, answerId],
    };
  }

  acceptRegenerate(route, entry, sessionId, body) {
    const snapshot = entry.snapshot;
    const timestamp = new Date().toISOString();
    const targetIndex = snapshot.messages.findIndex(
      (message) => message.role === "ASSISTANT" && message.messageId === body.targetMessageId,
    );
    if (targetIndex < 0) {
      return json(route, 404, { code: "QA_NOT_FOUND", message: "对象不存在或不可见。" });
    }
    const target = snapshot.messages[targetIndex];
    const question = snapshot.messages.find(
      (message) => message.messageId === target.parentMessageId,
    );
    if (!question) {
      return json(route, 404, { code: "QA_NOT_FOUND", message: "对象不存在或不可见。" });
    }
    const questionIndex = snapshot.messages.indexOf(question);
    const answerId = randomUUID();
    const answer = {
      messageId: answerId,
      parentMessageId: question.messageId,
      role: "ASSISTANT",
      status: "QUEUED",
      thinking: null,
      content: "",
      queryTokenUsage: unknownUsage(),
      createdAt: timestamp,
    };
    const siblingIds = [
      ...(snapshot.siblings?.find((item) => item.messageId === target.messageId)?.siblingIds ?? [
        target.messageId,
      ]),
      answerId,
    ];
    entry.snapshot = {
      ...snapshot,
      messages: [...snapshot.messages.slice(0, questionIndex), question, answer],
      historyRevision: String(Number(snapshot.historyRevision) + 1),
      throughSeq: String(Number(snapshot.throughSeq) + 1),
      tailAnswerVersionId: answerId,
      activeGeneration: { answerVersionId: answerId, state: "QUEUED" },
      siblings: [
        ...(snapshot.siblings ?? []).filter((item) => item.messageId !== answerId),
        {
          messageId: answerId,
          siblingIds,
          selectedIndex: siblingIds.length - 1,
          siblingAnswerIds: siblingIds,
        },
      ],
    };
    entry.lastActivityAt = timestamp;
    return json(route, 202, {
      questionVersionId: question.messageId,
      answerVersionId: answerId,
      historyRevision: entry.snapshot.historyRevision,
      requestId: body.requestId,
      sync: "CURRENT",
      streamUrl: `/api/v1/qa/sessions/${sessionId}/events`,
      snapshot: entry.snapshot,
    });
  }

  activeAnswer({ route, match, body }) {
    const sessionId = match[1];
    const entry = this.findSession(sessionId);
    if (!entry) {
      return json(route, 404, { code: "QA_NOT_FOUND", message: "会话不存在或不可见。" });
    }
    if (body?.expectedHistoryRevision !== entry.snapshot.historyRevision) {
      return json(route, 409, {
        code: "HISTORY_CHANGED",
        message: "会话记录已变化，请刷新后重试。",
        details: { snapshot: entry.snapshot },
      });
    }
    const switched = this.state.answerSwitch[sessionId]?.[body?.answerVersionId];
    if (switched) {
      entry.snapshot = {
        ...switched,
        historyRevision: String(Number(entry.snapshot.historyRevision) + 1),
        throughSeq: String(Number(entry.snapshot.throughSeq) + 1),
      };
      entry.lastActivityAt = new Date().toISOString();
    }
    return json(route, 200, entry.snapshot);
  }

  deleteMessage({ route, url, match }) {
    const sessionId = match[1];
    const messageId = match[2];
    if (this.state.deleteMessageFailure) {
      const failure = this.state.deleteMessageFailure;
      this.state.deleteMessageFailure = null;
      return json(route, failure.status, failure);
    }
    const entry = this.findSession(sessionId);
    if (!entry || this.state.deletedSessions.has(sessionId)) {
      return json(route, 404, { code: "QA_NOT_FOUND", message: "对象不存在或不可见。" });
    }
    if (url.searchParams.get("expectedHistoryRevision") !== entry.snapshot.historyRevision) {
      return json(route, 409, {
        code: "HISTORY_CHANGED",
        message: "会话记录已变化，请刷新后重试。",
        details: { snapshot: entry.snapshot },
      });
    }
    const index = entry.snapshot.messages.findIndex((message) => message.messageId === messageId);
    if (index < 0) {
      return json(route, 404, { code: "QA_NOT_FOUND", message: "对象不存在或不可见。" });
    }
    if (entry.snapshot.messages[index].role === "ASSISTANT") {
      return json(route, 422, {
        code: "INVALID_REQUEST",
        message: "助手消息不能删除。",
        details: { fields: ["messageId"] },
      });
    }
    const remaining = entry.snapshot.messages.slice(0, index);
    const tail = [...remaining].reverse().find((message) => message.role === "ASSISTANT");
    entry.snapshot = {
      ...entry.snapshot,
      messages: remaining,
      tailAnswerVersionId: tail?.messageId ?? null,
      historyRevision: String(Number(entry.snapshot.historyRevision) + 1),
    };
    entry.lastActivityAt = new Date().toISOString();
    return json(route, 200, entry.snapshot);
  }

  beginUpload({ route, match, body }) {
    if (this.state.failNextUpload) {
      this.state.failNextUpload = false;
      return json(route, 503, {
        code: "DEPENDENCY_UNAVAILABLE",
        message: "附件服务暂不可用，请稍后重试。",
      });
    }
    const requestKey = `${match[1]}:${body?.requestId ?? ""}`;
    const existingId = this.state.uploadByRequest.get(requestKey);
    const existing = existingId ? this.state.uploads.get(existingId) : undefined;
    const uploadId = existing ? existingId : randomUUID();
    if (!existing) {
      this.state.uploadByRequest.set(requestKey, uploadId);
      this.state.uploads.set(uploadId, {
        sessionId: match[1],
        requestId: body?.requestId,
        filename: body?.filename ?? "attachment.pdf",
        mediaType: body?.fileSpec?.mediaType ?? "application/pdf",
        sizeBytes: body?.fileSpec?.sizeBytes ?? 128,
        putSucceeded: false,
        confirmedView: null,
      });
    }
    return json(route, 201, {
      uploadId,
      putUrl: `https://oss.example.test/upload/${uploadId}`,
      requiredHeaders: { "Content-Type": body?.fileSpec?.mediaType ?? "application/pdf" },
      uploadExpiresAt: new Date(Date.now() + 60_000).toISOString(),
    });
  }

  confirmUpload({ route, match }) {
    this.state.confirmRequests.push(match[2]);
    if (this.state.failNextConfirm) {
      const failure = this.state.failNextConfirm;
      this.state.failNextConfirm = null;
      return json(route, failure.status, {
        code: failure.code ?? "STORAGE_UNAVAILABLE",
        message: "附件服务暂不可用，请稍后重试。",
      });
    }
    const upload = this.state.uploads.get(match[2]);
    if (!upload || !upload.putSucceeded) {
      return json(route, 404, { code: "QA_NOT_FOUND", message: "对象不存在或不可见。" });
    }
    if (!upload.confirmedView) {
      const attachmentId = randomUUID();
      const expirations = this.state.attachmentExpiryByFilename;
      upload.confirmedView = {
        attachmentId,
        filename: upload.filename,
        mediaType: upload.mediaType,
        sizeBytes: upload.sizeBytes,
        expiresAt: expirations.has(upload.filename)
          ? expirations.get(upload.filename)
          : new Date(Date.now() + 60 * 60 * 1000).toISOString(),
        availability: "AVAILABLE",
      };
      this.state.attachments.set(attachmentId, upload.confirmedView);
    }
    const view = upload.confirmedView;
    return json(route, 200, view);
  }

  openAttachment({ route, match }) {
    const upload = [...this.state.uploads.values()].find(
      (item) => item.confirmedView?.attachmentId === match[2],
    );
    if (upload?.mediaType.startsWith("image/") && upload.content) {
      return route.fulfill({ status: 200, contentType: upload.mediaType, body: upload.content });
    }
    return route.fulfill({
      status: 302,
      headers: { location: "https://oss.example.test/object/sample.pdf" },
    });
  }

  openCitation({ route }) {
    return route.fulfill({
      status: 200,
      contentType: "text/html",
      body: "<title>citation-opened</title><p>citation opened</p>",
    });
  }
}

export function createQaDouble() {
  const server = new QaFakeServer();
  const state = server.state;
  return {
    state,
    attach: (page) => server.attach(page),
    seedSession: (snapshot, options) => server.seedSession(snapshot, options),
    scriptStream: (sessionId, handler) => state.streams.set(sessionId, handler),
    clearStreamScript: (sessionId) => state.streams.delete(sessionId),
    holdUpload: () => {
      let release;
      const promise = new Promise((resolve) => {
        release = resolve;
      });
      state.uploadGate = { promise };
      return () => {
        state.uploadGate = null;
        release();
      };
    },
    holdGetSession: () => {
      let release;
      const promise = new Promise((resolve) => {
        release = resolve;
      });
      state.getSessionGate = { promise };
      return () => {
        state.getSessionGate = null;
        release();
      };
    },
    failNextGeneration: (failure) => {
      state.failNextGeneration = failure;
    },
    failNextUpload: () => {
      state.failNextUpload = true;
    },
    failNextPut: (status = 503, code = "SimulatedPutFailure") => {
      state.failNextPut = { status, code };
    },
    failNextConfirm: (status = 503, code = "STORAGE_UNAVAILABLE") => {
      state.failNextConfirm = { status, code };
    },
    answerSwitch: (sessionId, map) => {
      state.answerSwitch = { ...state.answerSwitch, [sessionId]: map };
    },
    historicalSnapshot: (snapshot) => {
      state.historicalSnapshot = {
        ...state.historicalSnapshot,
        [snapshot.tailAnswerVersionId]: snapshot,
      };
    },
    branchSnapshot,
  };
}
