import assert from "node:assert/strict";
import { test } from "node:test";
import {
  applyNotificationRead,
  isNotificationRead,
  notificationSourceActionLabel,
  notificationSubjectLabel,
  resolveNotificationSource,
} from "../src/notifications.ts";

const id = (n) => `00000000-0000-4000-8000-${String(n).padStart(12, "0")}`;

function notification(overrides = {}) {
  return {
    notificationId: id(1),
    subjectType: "COURSE_MAINTENANCE_ITEM",
    subjectId: id(2),
    eventType: "COURSE_MAINTENANCE_ITEM_CREATED",
    summary: "有课程维护事项等待接手",
    createdAt: "2026-12-18T00:00:00Z",
    readAt: null,
    ...overrides,
  };
}

test("notification read state is derived only from readAt", () => {
  assert.equal(isNotificationRead(notification()), false);
  assert.equal(isNotificationRead(notification({ read: true, readAt: null })), false);
  assert.equal(
    isNotificationRead(notification({ read: false, readAt: "2026-12-18T01:00:00Z" })),
    true,
  );
});

test("applying a read receipt updates only readAt", () => {
  const page = { items: [notification()], total: 1, page: 1, size: 20 };
  const updated = applyNotificationRead(page, id(1), "2026-12-18T01:00:00Z");
  assert.equal(updated.items[0].readAt, "2026-12-18T01:00:00Z");
  assert.equal(Object.hasOwn(updated.items[0], "read"), false);
  assert.equal(page.items[0].readAt, null);
});

test("notification source resolution accepts only current canonical identifiers", () => {
  const item = notification();
  assert.deepEqual(resolveNotificationSource(item), {
    kind: "maintenance",
    itemId: id(2),
    transferScoped: false,
  });
  const transfer = notification({
    eventType: "COURSE_TRANSFER_REQUESTED",
    transferId: id(3),
  });
  assert.deepEqual(resolveNotificationSource(transfer), {
    kind: "maintenance",
    itemId: id(2),
    transferScoped: true,
    transferId: id(3),
  });
  assert.deepEqual(
    resolveNotificationSource(notification({ eventType: "COURSE_TRANSFER_REQUESTED" })),
    { kind: "unknown" },
  );
  assert.deepEqual(
    resolveNotificationSource(notification({ subjectType: "FEEDBACK", subjectId: id(4) })),
    { kind: "feedback", feedbackId: id(4) },
  );
  const courseReview = notification({
    subjectType: "COURSE_REVIEW_REQUEST",
    subjectId: id(5),
    eventType: "COURSE_REVIEW_SUBMITTED",
  });
  const resolvedReview = resolveNotificationSource(courseReview);
  assert.deepEqual(resolvedReview, { kind: "course-review", requestId: id(5) });
  assert.equal(notificationSubjectLabel("COURSE_REVIEW_REQUEST"), "课程审核申请");
  assert.equal(notificationSourceActionLabel(resolvedReview), "查看课程审核详情");
  assert.deepEqual(
    resolveNotificationSource(
      notification({
        subjectType: "COURSE_REVIEW_REQUEST",
        subjectId: id(5),
        eventType: "COURSE_REVIEW_DECIDED",
      }),
    ),
    { kind: "unknown" },
  );
  assert.deepEqual(resolveNotificationSource(notification({ subjectId: "not-a-uuid" })), {
    kind: "unknown",
  });
});
