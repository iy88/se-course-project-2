import type { components } from "@project2/api-client";

type AccountRole = components["schemas"]["AccountRole"];
type AccountStatus = components["schemas"]["AccountStatus"];
type TeacherQualificationStatus = components["schemas"]["TeacherQualificationStatus"];
type ApplicationStatus = components["schemas"]["TeacherApplicationStatus"];
type AccessLevel = components["schemas"]["AdminAccountView"]["accessLevel"];

export const fieldLabels = {
  avatar: "头像",
  displayName: "昵称",
  email: "邮箱",
  role: "角色",
  teacherQualificationStatus: "教师资格状态",
  accountStatus: "账号状态",
  applicationStatus: "申请状态",
  statement: "申请说明",
  createdAt: "创建时间",
  updatedAt: "更新时间",
  submittedAt: "提交时间",
  decidedAt: "决定时间",
  decidedBy: "决定人",
  rejectionReason: "驳回原因",
  actions: "操作",
} as const;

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

export const accessLevelLabels: Record<AccessLevel, string> = {
  STUDENT: "学生",
  PENDING_TEACHER: "教师资格审核中",
  TEACHER: "教师",
  ADMIN: "管理员",
  DISABLED: "已停用",
};

const invitationStatusLabels: Record<string, string> = {
  PENDING: "待激活",
  ACCEPTED: "已激活",
  CANCELLED: "已取消",
  EXPIRED: "已过期",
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
    return "—";
  }
  const parts: Record<string, string> = {};
  for (const part of dateTimeFormat.formatToParts(date)) {
    parts[part.type] = part.value;
  }
  return `${parts.year}-${parts.month}-${parts.day} ${parts.hour}:${parts.minute}`;
}

export function invitationStatusLabel(status: string): string {
  return invitationStatusLabels[status] ?? "状态待确认";
}
