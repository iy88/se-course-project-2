import { ApiError, type components } from "@project2/api-client";

type AccessLevel = components["schemas"]["AccessLevel"];
type Role = components["schemas"]["IdentityView"]["role"];
type TeacherQualificationStatus =
  components["schemas"]["IdentityView"]["teacherQualificationStatus"];
type AccountStatus = components["schemas"]["IdentityView"]["accountStatus"];

const accessLevelLabels: Record<AccessLevel, string> = {
  STUDENT: "学生",
  PENDING_TEACHER: "教师资格待批",
  TEACHER: "教师",
  ADMIN: "管理员",
};

const roleLabels: Record<Role, string> = {
  STUDENT: "学生",
  TEACHER: "教师",
  ADMIN: "管理员",
};

const qualificationLabels: Record<TeacherQualificationStatus, string> = {
  NONE: "未申请",
  PENDING: "待审核",
  APPROVED: "已通过",
  REJECTED: "已驳回",
};

const accountStatusLabels: Record<AccountStatus, string> = {
  ENABLED: "启用",
};

export function accessLevelLabel(value: AccessLevel): string {
  return accessLevelLabels[value];
}

export function roleLabel(value: Role): string {
  return roleLabels[value];
}

export function qualificationLabel(value: TeacherQualificationStatus): string {
  return qualificationLabels[value];
}

export function accountStatusLabel(value: AccountStatus): string {
  return accountStatusLabels[value];
}

export function formatTimestamp(value: string): string {
  return new Date(value).toLocaleString("zh-CN", { hour12: false });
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
