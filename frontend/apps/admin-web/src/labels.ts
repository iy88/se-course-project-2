import type { components } from "@project2/api-client";

type AccountRole = components["schemas"]["AccountRole"];
type AccountStatus = components["schemas"]["AccountStatus"];
type TeacherQualificationStatus = components["schemas"]["TeacherQualificationStatus"];
type ApplicationStatus = components["schemas"]["TeacherApplicationStatus"];
type ApplicationSource = components["schemas"]["AdminTeacherApplicationView"]["source"];
type AccessLevel = components["schemas"]["AdminAccountView"]["accessLevel"];

/**
 * Operator-facing wording for the values the API carries. The request keeps the published value
 * (sort token, enum name, filter parameter); only what the operator reads is translated.
 */
export const roleLabels: Record<AccountRole, string> = {
  STUDENT: "学生",
  TEACHER: "教师",
  ADMIN: "管理员",
};

export const accountStatusLabels: Record<AccountStatus, string> = {
  ENABLED: "已启用",
  DISABLED: "已停用",
};

export const qualificationLabels: Record<TeacherQualificationStatus, string> = {
  NONE: "未申请",
  PENDING: "待审核",
  APPROVED: "已通过",
  REJECTED: "已驳回",
};

export const applicationStatusLabels: Record<ApplicationStatus, string> = {
  PENDING: "待审核",
  APPROVED: "已通过",
  REJECTED: "已驳回",
};

export const applicationSourceLabels: Record<ApplicationSource, string> = {
  SELF_APPLIED: "本人申请",
  ADMIN_CREATED: "管理员创建",
};

export const accessLevelLabels: Record<AccessLevel, string> = {
  STUDENT: "学生",
  PENDING_TEACHER: "待批教师",
  TEACHER: "教师",
  ADMIN: "管理员",
  DISABLED: "已停用",
};

const invitationStatusLabels: Record<string, string> = {
  PENDING: "待激活",
  ACCEPTED: "已接受",
  EXPIRED: "已过期",
};

/** Ordering choices read as what they do, while the request keeps the API sort token. */
export const sortLabels: Record<string, string> = {
  "createdAt,desc": "创建时间：最新优先",
  "createdAt,asc": "创建时间：最早优先",
  "displayName,asc": "昵称：A→Z",
  "submittedAt,asc": "提交时间：最早优先",
  "submittedAt,desc": "提交时间：最新优先",
};

const dateTimeFormat = new Intl.DateTimeFormat("en-CA", {
  timeZone: "Asia/Shanghai",
  year: "numeric",
  month: "2-digit",
  day: "2-digit",
  hour: "2-digit",
  minute: "2-digit",
  hourCycle: "h23",
});

/**
 * Renders an API timestamp with the offset it is rendered in, so an operator never has to guess
 * whether a raw UTC value is local time. The request and response values stay unchanged.
 */
export function formatDateTime(value: string): string {
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) {
    return value;
  }
  const parts: Record<string, string> = {};
  for (const part of dateTimeFormat.formatToParts(date)) {
    parts[part.type] = part.value;
  }
  return `${parts.year}-${parts.month}-${parts.day} ${parts.hour}:${parts.minute} (UTC+8)`;
}

export function invitationStatusLabel(status: string): string {
  return invitationStatusLabels[status] ?? status;
}

export function sortLabel(value: string): string {
  return sortLabels[value] ?? value;
}
