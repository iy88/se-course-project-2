import { ApiError } from "@project2/api-client";
import { api } from "../../api";
import type {
  QaAttachmentView,
  QaCreateSessionRequest,
  QaGenerationAccepted,
  QaGenerationRequest,
  QaSessionPage,
  QaSessionSnapshot,
} from "./types";

const uuidPattern = /^[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}$/iu;

export function isUuid(value: string | undefined): value is string {
  return value !== undefined && uuidPattern.test(value);
}

function resourceId(value: string): string {
  if (!isUuid(value)) throw new TypeError("Expected a UUID resource identifier.");
  return value;
}

export const qaApi = {
  createSession: (body: QaCreateSessionRequest) =>
    api.request<QaSessionSnapshot>("/qa/sessions", { method: "POST", body }),
  listSessions: (query: { page: number; size: number }) =>
    api.request<QaSessionPage>("/qa/sessions", { query }),
  getSession: (sessionId: string, answerVersionId?: string) =>
    api.request<QaSessionSnapshot>(`/qa/sessions/${resourceId(sessionId)}`, {
      query: answerVersionId === undefined ? undefined : { answerVersionId },
    }),
  acceptGeneration: (sessionId: string, body: QaGenerationRequest) =>
    api.request<QaGenerationAccepted>(`/qa/sessions/${resourceId(sessionId)}/generations`, {
      method: "POST",
      body,
    }),
  activateAnswer: (
    sessionId: string,
    body: { answerVersionId: string; expectedHistoryRevision: string },
  ) =>
    api.request<QaSessionSnapshot>(`/qa/sessions/${resourceId(sessionId)}/active-answer`, {
      method: "PUT",
      body,
    }),
  deleteSession: (sessionId: string) =>
    api.request<void>(`/qa/sessions/${resourceId(sessionId)}`, { method: "DELETE" }),
  deleteMessage: (sessionId: string, messageId: string, expectedHistoryRevision: string) =>
    api.request<QaSessionSnapshot>(
      `/qa/sessions/${resourceId(sessionId)}/messages/${resourceId(messageId)}`,
      { method: "DELETE", query: { expectedHistoryRevision } },
    ),
  beginAttachmentUpload: (
    sessionId: string,
    body: {
      requestId: string;
      filename: string;
      fileSpec: {
        mediaType: string;
        sizeBytes: number;
        checksumAlgorithm: string;
        checksum: string;
      };
    },
  ) =>
    api.request<{
      uploadId: string;
      putUrl: string;
      requiredHeaders: Record<string, string>;
      uploadExpiresAt: string;
    }>(`/qa/sessions/${resourceId(sessionId)}/attachments/uploads`, { method: "POST", body }),
  confirmAttachment: (sessionId: string, uploadId: string) =>
    api.request<QaAttachmentView>(
      `/qa/sessions/${resourceId(sessionId)}/attachments/uploads/${resourceId(uploadId)}/confirm`,
      { method: "POST" },
    ),
  openAttachment: async (sessionId: string, attachmentId: string) => {
    const response = await fetch(
      `/api/v1/qa/sessions/${resourceId(sessionId)}/attachments/${resourceId(attachmentId)}/open`,
      { credentials: "include" },
    );
    if (!response.ok) {
      let message = "附件暂时无法打开。";
      let code = "ATTACHMENT_OPEN_FAILED";
      try {
        const body = (await response.json()) as { code?: string; message?: string };
        if (typeof body.code === "string") code = body.code;
        if (typeof body.message === "string") message = body.message;
      } catch {
        // The response was not JSON; keep the generic message.
      }
      throw new ApiError(code, message, response.status);
    }
    const url = response.url;
    if (url) window.open(url, "_blank", "noopener,noreferrer");
  },
  citationOpenHref: (
    sessionId: string,
    answerVersionId: string,
    citationId: string,
    visitId: string,
  ) =>
    `/api/v1/qa/sessions/${resourceId(sessionId)}/answers/${resourceId(answerVersionId)}/citations/${resourceId(citationId)}/open?visitId=${resourceId(visitId)}`,
  submitAnswerFeedback: (
    body: {
      targetType: "answer" | "citation";
      targetId: string;
      type: "answer_error" | "citation_issue";
      description: string;
    },
    idempotencyKey: string,
  ) =>
    api.request<{ feedbackId: string }>("/feedbacks", {
      method: "POST",
      body,
      headers: { "Idempotency-Key": idempotencyKey },
    }),
};

export function snapshotFromError(error: unknown): QaSessionSnapshot | null {
  if (!(error instanceof ApiError)) return null;
  const details = error.details;
  if (typeof details !== "object" || details === null) return null;
  const snapshot = (details as { snapshot?: unknown }).snapshot;
  if (typeof snapshot !== "object" || snapshot === null) return null;
  const candidate = snapshot as Partial<QaSessionSnapshot>;
  return typeof candidate.sessionId === "string" && Array.isArray(candidate.messages)
    ? (candidate as QaSessionSnapshot)
    : null;
}

const errorMessages: Record<string, string> = {
  REQUEST_ID_REUSED: "请求标识已用于不同内容，请重新发送。",
  GENERATION_IN_PROGRESS: "当前正在生成回答，请稍候。",
  HISTORY_CHANGED: "会话记录已变化，已为你刷新。",
  SESSION_ARCHIVED: "会话已归档，仅可继续阅读。",
  QA_CONTEXT_LIMIT_EXCEEDED: "本轮输入超出上下文上限，请缩短输入或新建会话。",
  QA_CONTEXT_COUNT_UNAVAILABLE: "暂时无法确认上下文用量，请稍后重试。",
  MODEL_BUDGET_EXCEEDED: "模型调用额度已用完，请稍后再试。",
  MODEL_BUDGET_CONCURRENCY_LIMITED: "当前使用人数较多，请稍后重试。",
  ATTACHMENT_EXPIRED: "文件已过期。",
  SOURCE_UNAVAILABLE: "所引用的资料当前不可打开。",
  CSRF_INVALID: "请求未能通过校验，请刷新页面后重试。",
  AUTHENTICATION_REQUIRED: "登录状态已失效，请重新登录。",
};

export function qaErrorMessage(error: unknown): string {
  if (error instanceof ApiError)
    return errorMessages[error.code] ?? error.message ?? "请求失败，请重试。";
  if (error instanceof Error && error.message) return error.message;
  return "请求失败，请重试。";
}

export function errorStatus(error: unknown): number | undefined {
  return error instanceof ApiError ? error.status : undefined;
}

export function errorCode(error: unknown): string | undefined {
  return error instanceof ApiError ? error.code : undefined;
}
