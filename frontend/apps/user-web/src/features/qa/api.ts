import { ApiError } from "@project2/api-client";
import type { QaSessionSnapshot } from "./types";

const uuidPattern = /^[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}$/iu;

export function isUuid(value: string | undefined): value is string {
  return value !== undefined && uuidPattern.test(value);
}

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

export const CONTEXT_LIMIT_CODE = "QA_CONTEXT_LIMIT_EXCEEDED";
export const CONTEXT_LIMIT_MESSAGE = "本轮输入超出上下文上限，请缩短问题、减少附件或新建对话。";

const errorMessages: Record<string, string> = {
  REQUEST_ID_REUSED: "请求标识已用于不同内容，请重新发送。",
  GENERATION_IN_PROGRESS: "当前正在生成回答，请稍候。",
  HISTORY_CHANGED: "会话记录已变化，已为你刷新。",
  SESSION_ARCHIVED: "会话已归档，仅可继续阅读。",
  [CONTEXT_LIMIT_CODE]: CONTEXT_LIMIT_MESSAGE,
  QA_CONTEXT_COUNT_UNAVAILABLE: "暂时无法确认上下文用量，请稍后重试。",
  MODEL_BUDGET_EXCEEDED: "模型调用额度已用完，请稍后再试。",
  MODEL_BUDGET_CONCURRENCY_LIMITED: "当前使用人数较多，请稍后重试。",
  ATTACHMENT_MISSING: "附件原件缺失，请重新上传。",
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
