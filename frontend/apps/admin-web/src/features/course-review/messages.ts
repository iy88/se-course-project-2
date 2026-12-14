import { ApiError } from "@project2/api-client";

const messagesByCode: Record<string, string> = {
  REVIEW_FORBIDDEN: "当前账号没有审核权限。",
  REVIEW_REQUEST_CLOSED: "该申请已结束，不能再次决定。",
  DRAFT_REVISION_STALE: "草稿在送审后已更新，请驳回并要求重新送审。",
  BINDING_MATERIAL_NOT_AVAILABLE: "绑定资料当前不可用，不能通过。",
  MODIFICATION_REQUIREMENT_REQUIRED: "已标记要求修改，请填写修改要求。",
  INVALID_DECISION: "通过决定不能携带要求修改字段。",
  COURSE_NOT_PUBLISHED: "课程当前没有上线内容。",
  SNAPSHOT_CONFLICT: "课程快照已变化，请刷新后重试。",
  COURSE_NOT_FOUND: "课程不存在或已不可查看。",
  MATERIAL_NOT_FOUND: "资料不存在或已不可查看。",
  FORBIDDEN: "当前账号没有此操作权限。",
  INPUT_INVALID: "填写内容不符合要求，请检查后重试。",
  INVALID_REQUEST: "请求内容无效，请检查后重试。",
  NETWORK_ERROR: "网络连接不稳定，请重试。",
};

/** Operator-facing copy for course review and taxonomy actions. */
export function courseReviewErrorMessage(
  error: unknown,
  fallback = "操作未完成，请稍后重试。",
): string {
  if (!(error instanceof ApiError)) {
    return fallback;
  }
  return messagesByCode[error.code] ?? fallback;
}

export function isCourseReviewConflict(error: unknown): boolean {
  return error instanceof ApiError && error.status === 409;
}
