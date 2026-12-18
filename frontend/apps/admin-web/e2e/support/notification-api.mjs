// Shared notification inbox endpoints (NT-01 to NT-03) for the admin-web double.

import { failure, isFailure, ok, paginate, requireAdmin } from "./http.mjs";
import { MAINTENANCE_IDS } from "./maintenance-api.mjs";
import { FEEDBACK_IDS } from "./feedback-api.mjs";

export const NOTIFICATION_IDS = {
  maintenanceTransfer: "11111111-aaaa-4aaa-8aaa-000000000001",
  maintenanceFallback: "11111111-aaaa-4aaa-8aaa-000000000002",
  feedbackFallback: "11111111-aaaa-4aaa-8aaa-000000000003",
  feedbackRead: "11111111-aaaa-4aaa-8aaa-000000000004",
  unknown: "11111111-aaaa-4aaa-8aaa-000000000005",
  courseReviewSubmitted: "11111111-aaaa-4aaa-8aaa-000000000006",
};

const COURSE_REVIEW_REQUEST_ID = "abababab-abab-4bab-8bab-abababababab";

export const TRANSFER_IDS = {
  original: "bbbbbbbb-1111-4111-8111-000000000001",
  newer: "bbbbbbbb-1111-4111-8111-000000000002",
};

export function seedNotifications() {
  return [
    {
      notificationId: NOTIFICATION_IDS.maintenanceTransfer,
      subjectType: "COURSE_MAINTENANCE_ITEM",
      subjectId: MAINTENANCE_IDS.transfer,
      eventType: "COURSE_TRANSFER_REQUESTED",
      transferId: TRANSFER_IDS.original,
      summary: "收到课程维护事项移交请求",
      createdAt: "2026-12-04T21:10:00+08:00",
      readAt: null,
    },
    {
      notificationId: NOTIFICATION_IDS.maintenanceFallback,
      subjectType: "COURSE_MAINTENANCE_ITEM",
      subjectId: MAINTENANCE_IDS.fallback,
      eventType: "COURSE_ADMIN_FALLBACK",
      summary: "有课程维护事项等待接手",
      createdAt: "2026-12-04T20:30:00+08:00",
      readAt: null,
    },
    {
      notificationId: NOTIFICATION_IDS.feedbackFallback,
      subjectType: "FEEDBACK",
      subjectId: FEEDBACK_IDS.assigned,
      eventType: "FEEDBACK_ADMIN_FALLBACK",
      summary: "有一条资料内容反馈交由管理员处理",
      createdAt: "2026-12-04T20:00:00+08:00",
      readAt: null,
    },
    {
      notificationId: NOTIFICATION_IDS.unknown,
      subjectType: "FUTURE_SOURCE",
      subjectId: "99999999-9999-4999-8999-000000000001",
      eventType: "FUTURE_EVENT",
      summary: "未来通知类型",
      createdAt: "2026-12-04T19:30:00+08:00",
      readAt: null,
    },
    {
      notificationId: NOTIFICATION_IDS.feedbackRead,
      subjectType: "FEEDBACK",
      subjectId: FEEDBACK_IDS.conclusion,
      eventType: "FEEDBACK_REPLIED",
      summary: "你的反馈已回复",
      createdAt: "2026-12-04T19:05:00+08:00",
      readAt: "2026-12-04T19:07:00+08:00",
    },
    {
      notificationId: NOTIFICATION_IDS.courseReviewSubmitted,
      subjectType: "COURSE_REVIEW_REQUEST",
      subjectId: COURSE_REVIEW_REQUEST_ID,
      eventType: "COURSE_REVIEW_SUBMITTED",
      summary: "有新的课程审核申请等待审核",
      createdAt: "2026-12-04T19:00:00+08:00",
      readAt: null,
    },
  ];
}

export function notificationView(entry) {
  return {
    ...entry,
    readAt: entry.readAt ?? null,
  };
}

function sorted(state) {
  return [...state.notifications].sort(
    (left, right) =>
      right.createdAt.localeCompare(left.createdAt) ||
      right.notificationId.localeCompare(left.notificationId),
  );
}

export function listNotifications(state, request) {
  const admin = requireAdmin(state);
  if (isFailure(admin)) return admin;
  const query = request.query ?? {};
  state.notificationRequests.push(query);
  let rows = sorted(state);
  if (query.unreadOnly === "true") rows = rows.filter((entry) => entry.readAt === null);
  const page = paginate(rows, query);
  return ok(200, { ...page, items: page.items.map(notificationView) });
}

export function unreadCount(state) {
  const admin = requireAdmin(state);
  if (isFailure(admin)) return admin;
  return ok(200, {
    unreadCount: state.notifications.filter((entry) => entry.readAt === null).length,
  });
}

export function markRead(state, request, params) {
  const admin = requireAdmin(state);
  if (isFailure(admin)) return admin;
  const entry = state.notifications.find((item) => item.notificationId === params[0]);
  if (!entry) return failure(404, "NOTIFICATION_NOT_FOUND", "通知不存在或不可查看。");
  if (entry.readAt === null) entry.readAt = "2026-12-04T21:12:00+08:00";
  state.notificationReadCalls.push({ notificationId: entry.notificationId });
  return ok(200, { notificationId: entry.notificationId, readAt: entry.readAt });
}
