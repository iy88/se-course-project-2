import { ApiError } from "@project2/api-client";

/** Stable error codes from the account contract, phrased as what the operator can do next. */
const messagesByCode: Record<string, string> = {
  INVALID_CREDENTIALS: "邮箱或密码不正确。",
  ACCOUNT_DISABLED: "该账号已停用，不能进入管理端。",
  CSRF_INVALID: "本次提交已失效，请刷新页面后重试。",
  INPUT_INVALID: "填写内容不符合要求，请检查后重试。",
  ACCOUNT_ENTRY_RATE_LIMITED: "尝试过于频繁，请稍后再试。",
  EMAIL_VERIFICATION_RATE_LIMITED: "发送过于频繁，请稍后再试。",
  AUTHENTICATION_REQUIRED: "需要重新登录。",
  AUTHENTICATION_UNAVAILABLE: "暂时无法确认登录状态，请重试。",
  DEPENDENCY_UNAVAILABLE: "当前操作暂不可用，请稍后重试。",
  FORBIDDEN: "当前账号没有此操作权限。",
  REVISION_CONFLICT: "内容已更新，请刷新后重试。",
  TEACHER_APPLICATION_NOT_PENDING: "该申请已处理，不能再次决定。",
  TEACHER_APPLICATION_NOT_FOUND: "该申请不存在或已不可查看。",
  ACCOUNT_NOT_FOUND: "账号不存在。",
  ADMIN_ACCOUNT_DISABLE_FORBIDDEN: "管理员账号不能被停用。",
  EMAIL_IN_USE: "该邮箱已有账号，不能重复邀请。",
  INVITATION_CONFLICT: "该邮箱已有其他未完成的邀请。",
  EMAIL_VERIFICATION_INVALID: "邀请链接无效、已过期或已使用。请重新获取链接。",
  UNSUPPORTED_FILE_TYPE: "不支持该文件类型，请换成 PDF 或图片后重试。",
  FILE_ALREADY_EXISTS: "该版本已有文件，请刷新版本状态后重试。",
  FILE_BINDING_CHANGED: "该版本的文件已变化，请刷新后重试。",
  VERSION_FROZEN: "该版本已冻结，不能再修改。",
  CANDIDATE_ALREADY_EXISTS: "该资料已有待提交的候选版本，请先处理该版本。",
  CANDIDATE_ALREADY_SUBMITTED: "该候选版本已送审。",
  FILE_NOT_CONFIRMED: "文件尚未确认，不能送审。",
  NO_FILE: "该版本还没有文件，不能送审。",
  MATERIAL_NOT_MAINTAINED: "你不是该资料的维护人，无法执行此操作。",
  MAINTAINER_INELIGIBLE: "该账号不能成为资料维护人。",
  EXTRACTION_NOT_READY: "提取尚未完成，暂时不能通过审核。",
  EXTRACTION_NOT_RETRYABLE: "当前提取状态不能重试。",
  REVIEW_ALREADY_DECIDED: "该版本已审核，不能再次决定。",
  CANDIDATE_INVALIDATED: "该发布候选已失效，不能重试；请上传新版本后重新送审。",
  CANDIDATE_SUPERSEDED: "该发布候选已作废或不再属于当前资料版本。",
  PUBLICATION_NOT_RETRYABLE: "只有发布失败的版本可以重试。",
  VERSION_NOT_PENDING: "该版本不在待审状态。",
  IMPACT_CHANGED: "撤下影响已变化，请重新确认影响后再决定。",
  IMPACT_NOT_CONFIRMED: "请先确认撤下影响，再作出决定。",
  TAKEDOWN_TARGET_CHANGED: "撤下对象已变化，请重新确认影响。",
  TAKEDOWN_REQUEST_EXISTS: "该资料已有待处理的撤下申请。",
  TAKEDOWN_REQUEST_CLOSED: "该撤下申请已结束，不能继续操作。",
  MATERIAL_NOT_AVAILABLE: "该资料当前没有可撤下的版本。",
  UPLOAD_NOT_FOUND: "上传凭证不存在或已过期，请重新上传。",
  UPLOAD_MISMATCH: "上传凭证与所选文件不匹配，请重新上传。",
  IDEMPOTENCY_CONFLICT: "重复提交的内容不一致，请刷新页面后重试。",
  INVALID_REQUEST: "请求参数不符合要求，请检查后重试。",
  NETWORK_ERROR: "网络连接不稳定，请重试。",
};

const defaultMessage = "操作未完成，请稍后重试。";

/**
 * Turns a failure into one sentence of operator-facing text. A rate limit only states the waiting
 * time when the server published it; the client never guesses or replays automatically.
 */
export function apiErrorMessage(error: unknown, fallback = defaultMessage): string {
  if (!(error instanceof ApiError)) {
    return fallback;
  }
  const message = messagesByCode[error.code] ?? fallback;
  if (error.status === 429 && error.retryAfterSeconds !== undefined) {
    return `${message}约 ${error.retryAfterSeconds} 秒后可重试。`;
  }
  return message;
}

export function isConflict(error: unknown): boolean {
  return error instanceof ApiError && error.status === 409;
}

/**
 * Management views that read a protected resource explain the transport status before the code map:
 * a refusal or a dependency outage must not be phrased as a generic input problem.
 */
export function apiStatusMessage(error: unknown, fallback = defaultMessage): string {
  if (error instanceof ApiError) {
    switch (error.status) {
      case 401:
        return "需要重新登录。";
      case 403:
        return "当前账号没有此操作权限。";
      case 404:
        return "目标不存在或你没有查看权限。";
      case 409:
        if (error.code === "FEEDBACK_ASSIGNEE_INELIGIBLE")
          return "该账号已不是合格维护人，请重新选择。";
        return "内容已更新，请刷新后重试。";
      case 503:
        return "服务暂不可用，请稍后重试。";
      default:
        break;
    }
  }
  return apiErrorMessage(error, fallback);
}
