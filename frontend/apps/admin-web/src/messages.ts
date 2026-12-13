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
        return "内容已更新，请刷新后重试。";
      case 503:
        return "服务暂不可用，请稍后重试。";
      default:
        break;
    }
  }
  return apiErrorMessage(error, fallback);
}
