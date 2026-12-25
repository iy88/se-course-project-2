import type { components } from "@project2/api-client";
import type { StatisticsObjectType, StatisticsPeriod } from "./api";

type AccountRole = components["schemas"]["AccountRole"];
type AccountStatus = components["schemas"]["AccountStatus"];
type TeacherQualificationStatus = components["schemas"]["TeacherQualificationStatus"];
type TeacherInvitationStatus = components["schemas"]["TeacherInvitationStatus"];
type ApplicationStatus = components["schemas"]["TeacherApplicationStatus"];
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

const invitationStatusLabels: Record<TeacherInvitationStatus, string> = {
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
 * Renders an API timestamp in Beijing time, so an operator never has to guess which local clock
 * the value uses. The request and response values stay unchanged.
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

export function invitationStatusLabel(status: TeacherInvitationStatus): string {
  return invitationStatusLabels[status];
}

export const modelCallOutcomeLabels: Record<ModelCallOutcome, string> = {
  PREPARED: "未出站",
  SUCCEEDED: "成功",
  FAILED: "失败",
  UNKNOWN: "结果不明",
};

export const modelCallPurposeLabels: Record<ModelCallPurpose, string> = {
  QA_TITLE: "会话标题",
  QA_PLAN: "检索规划",
  QA_QUERY: "问答检索",
  QA_RERANK: "证据重排",
  QA_GENERATION: "回答生成",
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

export const feedbackTargetLabels: Record<FeedbackTargetType | "answer" | "citation", string> = {
  course: "课程",
  chapter: "章",
  section: "节",
  material: "资料",
  answer: "回答",
  citation: "引用",
};

const feedbackTypeLabels: Record<string, string> = {
  course_metadata: "课程信息",
  chapter_metadata: "章信息",
  section_content: "节内容",
  material_content: "资料内容",
  answer_error: "回答错误",
  citation_issue: "引用问题",
};

const handlerRoleLabels: Record<string, string> = {
  admin: "管理员",
  teacher: "教师",
  student: "学生",
};

export function feedbackTypeLabel(type: string): string {
  return feedbackTypeLabels[type] ?? "其他反馈";
}

export function feedbackStageLabel(stage: string): string {
  return (feedbackStageLabels as Record<string, string>)[stage] ?? "状态待确认";
}

export function feedbackTargetLabel(targetType: FeedbackTargetType): string {
  return feedbackTargetLabels[targetType];
}

export function handlerRoleLabel(role: string): string {
  return handlerRoleLabels[role.toLowerCase()] ?? "处理人";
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

export const statisticsPeriodLabels: Record<StatisticsPeriod, string> = {
  "24h": "近 24 小时",
  "7d": "近 7 天",
  "30d": "近 30 天",
};

export const statisticsObjectTypeLabels: Record<StatisticsObjectType, string> = {
  course: "课程",
  section: "节",
  material: "资料",
};

const countFormat = new Intl.NumberFormat("en-US");

/** Aggregate counts keep thousands separators; the API value stays a plain integer. */
export function groupedCountText(value: number): string {
  return countFormat.format(value);
}

function trimmedDecimal(value: number): string {
  return Number.isInteger(value) ? String(value) : value.toFixed(1);
}

/**
 * Reply latency is published in seconds but read as a duration: seconds below a minute, minutes
 * below an hour, hours below a day, days beyond it. A null average means none was recorded.
 */
export function replyDurationText(seconds: number | null): string {
  if (seconds === null) {
    return "未知";
  }
  if (seconds < 60) {
    return `${Math.round(seconds)} 秒`;
  }
  if (seconds < 3600) {
    return `${trimmedDecimal(seconds / 60)} 分钟`;
  }
  if (seconds < 86_400) {
    return `${trimmedDecimal(seconds / 3600)} 小时`;
  }
  return `${trimmedDecimal(seconds / 86_400)} 天`;
}

/** Only reported token counts contribute to aggregates. A null sum has no observations. */
export function statisticsTokenText(value: number | null): string {
  return value === null ? "未报告" : groupedCountText(value);
}
