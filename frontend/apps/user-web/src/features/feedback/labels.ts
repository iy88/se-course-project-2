import type { FeedbackListItem } from "./api";

type FeedbackTargetType = FeedbackListItem["targetType"];

export const userFeedbackStageLabels: Record<string, string> = {
  pending: "待处理",
  in_progress: "处理中",
  replied: "已回复",
};

const userFeedbackTargetLabels: Record<FeedbackTargetType | "answer" | "citation", string> = {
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

export function feedbackStageLabel(stage: string): string {
  return userFeedbackStageLabels[stage] ?? "状态待确认";
}

export function feedbackTypeLabel(type: string): string {
  return feedbackTypeLabels[type] ?? "其他反馈";
}

export function feedbackTargetLabel(targetType: FeedbackTargetType): string {
  return userFeedbackTargetLabels[targetType];
}

export function feedbackHandlerRoleLabel(role: string): string {
  return handlerRoleLabels[role.toLowerCase()] ?? "处理人";
}

const dateTimeFormat = new Intl.DateTimeFormat("zh-CN", {
  dateStyle: "medium",
  timeStyle: "short",
});

export function formatFeedbackDateTime(value: string): string {
  const date = new Date(value);
  return Number.isNaN(date.getTime()) ? value : dateTimeFormat.format(date);
}
