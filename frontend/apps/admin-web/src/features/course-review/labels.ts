import type { CourseReviewStatus, CourseReviewType, CourseTaxonomyEntry } from "./api";

export const reviewTypeLabels: Record<CourseReviewType, string> = {
  FIRST_PUBLISH: "首次上线",
  PRACTICE_UPDATE: "仅更新练习",
  UPDATE_PUBLISH: "更新上线",
  REPUBLISH: "重新上线",
  OFFLINE: "下线",
};

const snapshotEvents = new Map([
  ...Object.entries(reviewTypeLabels),
  ["CASCADE_OFFLINE", "关联下线"] as const,
]);

export function snapshotEventLabel(event: string) {
  return snapshotEvents.get(event) ?? "课程快照";
}

export const reviewStatusLabels: Record<CourseReviewStatus, string> = {
  OPEN: "待审核",
  APPROVED: "已通过",
  REJECTED: "已驳回",
  WITHDRAWN: "已撤回",
};

export const publicationProgressLabels = {
  NOT_STARTED: "尚未进入发布",
  PENDING: "等待核验与发布",
  PARTIAL_FAILURE: "随附资料核验失败",
  PUBLISHED: "已发布",
  FAILED: "发布失败",
  SUPERSEDED: "候选已作废",
  INVALIDATED: "候选已失效",
  OFFLINE: "已下线",
} as const;

const taxonomyStatusLabels: Record<CourseTaxonomyEntry["status"], string> = {
  ACTIVE: "已启用",
  PROPOSED: "待审核",
  DISABLED: "已停用",
};

export function taxonomyStatusLabel(status: string): string {
  return Object.hasOwn(taxonomyStatusLabels, status)
    ? taxonomyStatusLabels[status as CourseTaxonomyEntry["status"]]
    : "未知状态";
}
