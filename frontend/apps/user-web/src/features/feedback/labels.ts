export const userFeedbackStageLabels: Record<string, string> = {
  pending: "待处理",
  in_progress: "处理中",
  replied: "已回复",
};

export const userFeedbackTargetLabels: Record<string, string> = {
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

export function feedbackStageLabel(stage: string): string {
  return userFeedbackStageLabels[stage] ?? "状态待确认";
}

export function feedbackTypeLabel(type: string): string {
  return feedbackTypeLabels[type] ?? "其他反馈";
}

export function feedbackTargetLabel(targetType: string | undefined): string {
  if (!targetType) return "未知";
  return userFeedbackTargetLabels[targetType] ?? "目标待确认";
}

export function feedbackHandlerRoleLabel(role: string): string {
  return handlerRoleLabels[role] ?? "处理人";
}

const dateTimeFormat = new Intl.DateTimeFormat("zh-CN", {
  dateStyle: "medium",
  timeStyle: "short",
});

export function formatFeedbackDateTime(value: string): string {
  const date = new Date(value);
  return Number.isNaN(date.getTime()) ? value : dateTimeFormat.format(date);
}
