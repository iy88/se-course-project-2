import { ApiError, type components } from "@project2/api-client";

type AccessLevel = components["schemas"]["AccessLevel"];

const accessLevelLabels: Record<AccessLevel, string> = {
  STUDENT: "学生",
  PENDING_TEACHER: "教师资格审核中",
  TEACHER: "教师",
  ADMIN: "管理员",
};

export function accessLevelLabel(value: AccessLevel): string {
  return accessLevelLabels[value];
}

function rateLimitedMessage(error: ApiError): string {
  return error.retryAfterSeconds === undefined
    ? "操作过于频繁，请稍后手动重试。"
    : `操作过于频繁，请 ${error.retryAfterSeconds} 秒后再试。`;
}

/**
 * Copy for a failed sign-in. The server status and stable code pick the branch; a 503 keeps a
 * retryable message instead of looking like wrong credentials.
 */
export function signInErrorMessage(error: unknown): string {
  if (!(error instanceof ApiError)) {
    return "登录失败，请重试。";
  }
  switch (error.code) {
    case "INVALID_CREDENTIALS":
      return "邮箱或密码不正确。";
    case "ACCOUNT_DISABLED":
      return "该账号已停用，无法登录。";
    case "CSRF_INVALID":
      return "登录校验已失效，请重新获取登录信息后重试。";
    case "INVALID_REQUEST":
    case "INPUT_INVALID":
      return "邮箱或密码格式不正确，请检查后重试。";
    case "ACCOUNT_ENTRY_RATE_LIMITED":
      return rateLimitedMessage(error);
    case "AUTHENTICATION_UNAVAILABLE":
    case "DEPENDENCY_UNAVAILABLE":
      return "登录服务暂不可用，请稍后重试。";
    default:
      if (error.status === 429) return rateLimitedMessage(error);
      return error.message || "登录失败，请重试。";
  }
}

/** Copy for a failed identity check; the caller keeps its retry control visible. */
export function identityErrorMessage(error: unknown): string {
  if (error instanceof ApiError) {
    if (error.status === 503) {
      return "暂时无法确认登录状态，请稍后重试。";
    }
    return error.message || "暂时无法确认登录状态。";
  }
  return "暂时无法确认登录状态。";
}

export function entryContextErrorMessage(error: unknown): string {
  if (error instanceof ApiError) {
    if (error.code === "ACCOUNT_ENTRY_RATE_LIMITED" || error.status === 429) {
      return rateLimitedMessage(error);
    }
    return "登录服务暂不可用，请稍后重试。";
  }
  return "登录服务暂不可用，请稍后重试。";
}

export function signOutErrorMessage(error: unknown): string {
  if (error instanceof ApiError && error.status === 503) {
    return "退出未能确认，请重试。";
  }
  return "退出未完成，请重试。";
}

/** Copy for a failed course, outline or section read; the caller keeps a retry control. */
export function readingErrorMessage(error: unknown): string {
  if (!(error instanceof ApiError)) {
    return "无法读取内容，请检查网络后重试。";
  }
  switch (error.status) {
    case 401:
      return "登录状态已失效，请重新登录后继续。";
    case 404:
      return "课程或本节已下线。";
    case 409:
      return "内容已更新，请刷新版本后重试。";
    case 503:
      return "阅读服务暂不可用，请稍后重试。";
    default:
      return error.message || "无法读取内容，请重试。";
  }
}

/** Copy for a failed access confirmation; a 409 is a real conflict and is never hidden. */
export function visitErrorMessage(error: unknown): string {
  if (error instanceof ApiError && error.status === 409) {
    return "访问确认未通过：内容版本已更新，请刷新版本后重试。";
  }
  if (error instanceof ApiError && error.status === 503) {
    return "访问确认暂不可用，请稍后重试。";
  }
  return "访问确认未完成，请重试。";
}

/** Copy for a failed feedback submit, including the readable 404/409/503 contracts. */
export function feedbackErrorMessage(error: unknown): string {
  if (!(error instanceof ApiError)) {
    return "反馈未能提交，请检查网络后重试。";
  }
  if (error.code === "FB-4412") return "会话已删除，无法再提交这条反馈。";
  if (error.code === "FB-4413") return "反馈内容已变化，请刷新后重试。";
  switch (error.status) {
    case 400:
    case 422:
      return "内容不可反馈或填写不完整，请刷新后重试。";
    case 404:
      return "反馈目标已不可见，请刷新页面后重试。";
    case 409:
      return "相同反馈已提交，请在我的反馈中查看。";
    case 503:
      return "反馈服务暂不可用，请稍后重试。";
    default:
      return error.message || "反馈未能提交，请重试。";
  }
}

/** Copy for keyword search failures; quota denials stay readable instead of showing a generic error. */
export function courseSearchErrorMessage(error: unknown): string {
  if (!(error instanceof ApiError)) {
    return "暂时无法加载课程，请稍后重试。";
  }
  switch (error.code) {
    case "MODEL_BUDGET_EXCEEDED":
      return "模型调用额度已用完，请稍后重试或联系管理员。";
    case "MODEL_BUDGET_CONCURRENCY_LIMITED":
      return "当前模型调用较繁忙，请稍后重试。";
    default:
      return "暂时无法加载课程，请稍后重试。";
  }
}

/** True when a keyword search failed because the current account's model budget denied it. */
export function isQuotaSearchError(error: unknown): boolean {
  return (
    error instanceof ApiError &&
    (error.code === "MODEL_BUDGET_EXCEEDED" || error.code === "MODEL_BUDGET_CONCURRENCY_LIMITED")
  );
}

/** Copy for a failed self quota read; the caller keeps its retry control visible. */
export function llmQuotaErrorMessage(error: unknown): string {
  if (!(error instanceof ApiError)) {
    return "暂时无法加载模型调用额度，请稍后重试。";
  }
  if (error.status === 401) return "登录状态已失效，请重新登录后查看。";
  if (error.status === 403) return "当前账号不适用模型调用额度。";
  if (error.status === 503 || error.status === undefined) {
    return "模型调用额度暂不可用，请稍后重试。";
  }
  return "暂时无法加载模型调用额度，请稍后重试。";
}
