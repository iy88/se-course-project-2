import { ApiError } from "@project2/api-client";

const messagesByCode: Record<string, string> = {
  DRAFT_REVISION_CONFLICT: "草稿已被其他编辑更新，请核对后重试。",
  DRAFT_REVISION_STALE: "草稿内容已更新，请刷新后重新提交。",
  REVIEW_REQUEST_EXISTS: "该课程已有待审核申请。",
  REVIEW_REQUEST_CLOSED: "审核申请已结束，不能继续操作。",
  COURSE_NOT_PUBLISHED: "课程当前没有上线内容。",
  BINDING_RESTRICTED: "资料已限制关联，不能新增绑定。",
  BINDING_STILL_REFERENCED: "该绑定仍被正文引用，不能移除。",
  REFERENCE_BINDING_MISMATCH: "引用的逻辑文件不属于当前小节绑定。",
  REFERENCE_WITHOUT_BINDING: "正文引用标记缺少对应的资料绑定。",
  BINDING_MATERIAL_NOT_AVAILABLE: "绑定资料当前不可用。",
  MATERIAL_NOT_FOUND: "所选资料不存在或已不可用。",
  SECTION_NOT_FOUND: "所选章节不存在或已不属于本课程。",
  COURSE_NOT_FOUND: "课程不存在或已不可查看。",
  FORBIDDEN: "当前账号没有此操作权限。",
  INPUT_INVALID: "填写内容不符合要求，请检查后重试。",
  INVALID_REQUEST: "请求内容无效，请检查后重试。",
  INVALID_COVER_IMAGE: "请选择有效的 JPG 或 PNG 封面图片。",
  INVALID_COVER_UPLOAD: "封面图片不能超过 5 MB。",
  COVER_UPLOAD_NOT_FOUND: "封面图片上传未完成，请重新选择图片。",
  COURSE_COVER_NOT_FOUND: "课程封面尚未设置或当前不可查看。",
  NETWORK_ERROR: "网络连接不稳定，请重试。",
};

const fallback = "操作未完成，请稍后重试。";

export function courseErrorMessage(error: unknown, fallbackMessage = fallback): string {
  if (!(error instanceof ApiError)) {
    return fallbackMessage;
  }
  return messagesByCode[error.code] ?? fallbackMessage;
}

export function isDraftConflict(error: unknown): boolean {
  return error instanceof ApiError && error.code === "DRAFT_REVISION_CONFLICT";
}

export function isSectionNotFound(error: unknown): boolean {
  return error instanceof ApiError && error.code === "SECTION_NOT_FOUND";
}

export function isConflict(error: unknown): boolean {
  return error instanceof ApiError && error.status === 409;
}
