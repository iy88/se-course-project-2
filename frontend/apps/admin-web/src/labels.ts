import type { components } from "@project2/api-client";

type AccountRole = components["schemas"]["AccountRole"];
type AccountStatus = components["schemas"]["AccountStatus"];
type TeacherQualificationStatus = components["schemas"]["TeacherQualificationStatus"];
type ApplicationStatus = components["schemas"]["TeacherApplicationStatus"];
type AccessLevel = components["schemas"]["AdminAccountView"]["accessLevel"];
type ModelCallOutcome = components["schemas"]["ModelCallOutcome"];
type ModelCallPurpose = components["schemas"]["ModelCallPurpose"];
type ModelCallOperation = components["schemas"]["ModelCallAttempt"]["operation"];
type FeedbackStage = components["schemas"]["FeedbackListItem"]["stage"];
type FeedbackTargetType = components["schemas"]["FeedbackListItem"]["targetType"];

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

export const modelCallOutcomeLabels: Record<ModelCallOutcome, string> = {
  PREPARED: "未出站",
  SUCCEEDED: "成功",
  FAILED: "失败",
  UNKNOWN: "结果不明",
};

export const modelCallPurposeLabels: Record<ModelCallPurpose, string> = {
  SEARCH_QUERY: "搜索查询",
  COURSE_INDEX: "课程索引",
  MATERIAL_INDEX: "资料索引",
};

export const modelCallOperationLabels: Record<ModelCallOperation, string> = {
  EMBEDDING: "向量",
  GENERATION: "生成",
  RERANK: "重排",
};

export const feedbackStageLabels: Record<FeedbackStage, string> = {
  pending: "待处理",
  in_progress: "处理中",
  replied: "已回复",
};

export const feedbackTargetLabels: Record<FeedbackTargetType, string> = {
  course: "课程",
  chapter: "章",
  section: "节",
  material: "资料",
};

const feedbackTypeLabels: Record<string, string> = {
  course_metadata: "课程信息",
  chapter_metadata: "章信息",
  section_content: "节内容",
  material_content: "资料内容",
};

const handlerRoleLabels: Record<string, string> = {
  ADMIN: "管理员",
  TEACHER: "教师",
  STUDENT: "学生",
};

export function feedbackTypeLabel(type: string): string {
  return feedbackTypeLabels[type] ?? "其他反馈";
}

export function feedbackStageLabel(stage: string): string {
  return (feedbackStageLabels as Record<string, string>)[stage] ?? "状态待确认";
}

export function feedbackTargetLabel(targetType: string): string {
  return (feedbackTargetLabels as Record<string, string>)[targetType] ?? "目标待确认";
}

export function handlerRoleLabel(role: string): string {
  return handlerRoleLabels[role] ?? "处理人";
}

/**
 * Token columns keep the provider's raw mapping: a missing value is unknown, an embedding or rerank
 * output has no equivalent, and a value the provider reported as zero stays zero.
 */
export function tokenValueText(value: number | null): string {
  return value === null ? "未知" : String(value);
}

export function outputTokenText(operation: ModelCallOperation, value: number | null): string {
  return operation === "GENERATION" ? tokenValueText(value) : "不适用";
}

export function dimensionText(operation: ModelCallOperation, value: number | null): string {
  return operation === "EMBEDDING" ? tokenValueText(value) : "不适用";
}

export function countText(value: number | null | undefined): string {
  return typeof value === "number" ? String(value) : "未知";
}

export function latencyText(value: number | null): string {
  return value === null ? "未知" : `${value} ms`;
}

export function providerRequestIdText(value: string | null): string {
  return value ?? "无";
}
