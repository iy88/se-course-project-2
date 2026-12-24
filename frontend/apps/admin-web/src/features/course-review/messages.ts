import { ApiError } from "@project2/api-client";

const messagesByCode: Record<string, string> = {
  DIRECTORY_IN_USE: "已被上线课程引用的目录项无法停用。",
  DIRECTORY_REVISION_CONFLICT: "目录项已更新，请核对最新内容后重试。",
  DIRECTORY_NAME_EXISTS: "已存在同名目录项，无法启用。",
  REVIEW_REQUEST_CLOSED: "该申请已结束，不能再次决定。",
  DRAFT_REVISION_STALE: "草稿在送审后已更新，请驳回并要求重新送审。",
  BINDING_MATERIAL_NOT_AVAILABLE: "绑定资料当前不可用，不能通过。",
  MODIFICATION_REQUIREMENT_REQUIRED: "已标记要求修改，请填写修改要求。",
  INVALID_DECISION: "通过决定不能携带要求修改字段。",
  COURSE_NOT_PUBLISHED: "课程当前没有上线内容。",
  CANDIDATE_NOT_RETRYABLE: "该候选当前不在可重试的发布失败状态。",
  CANDIDATE_SUPERSEDED: "该发布候选已作废或不再属于当前课程版本。",
  CANDIDATE_INVALIDATED: "该发布候选因业务冲突已失效，不能重试；请通知教师修改后重新送审。",
  PUBLICATION_NOT_FOUND: "发布候选不存在或已不可查看。",
  PUBLICATION_NOT_PENDING: "发布候选当前状态不允许重试。",
  DEPENDENCY_UNAVAILABLE: "发布重试服务暂不可用，请稍后重试。",
  COURSE_NOT_FOUND: "课程不存在或已不可查看。",
  MATERIAL_NOT_FOUND: "资料不存在或已不可查看。",
  FORBIDDEN: "当前账号没有此操作权限。",
  INPUT_INVALID: "填写内容不符合要求，请检查后重试。",
  INVALID_REQUEST: "请求内容无效，请检查后重试。",
  EXTRACTION_NOT_READY: "随附资料尚未完成提取，暂不能联合通过。",
  MATERIAL_EXTRACTION_NOT_READY: "随附资料尚未完成提取，暂不能联合通过。",
  CANDIDATE_RESERVED_BY_JOINT_REVIEW: "该资料版本已随课程联合审核冻结，不能由独立资料入口处理。",
  REVIEW_FORBIDDEN: "当前账号没有审核权限。",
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
