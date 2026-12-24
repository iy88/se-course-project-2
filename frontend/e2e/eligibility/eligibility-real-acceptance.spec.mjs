import { mkdirSync, readFileSync } from "node:fs";
import { expect, test } from "@playwright/test";
import { expectMenuUnreadCount, openNotificationsFromMenu } from "../support/notification-menu.mjs";
import {
  api,
  assertSignedInCookies,
  attemptAdminSignIn,
  envRequired,
  expectDetailValue,
  loginAdmin,
  loginUser,
  loopbackBaseUrl,
  maintenanceAction,
  newContext,
  notifications,
  okApi,
  openNotificationsPage,
  openNotificationSource,
  requireUuid,
  screenshot,
  unreadCount,
  waitForNotification,
} from "./support.mjs";

// Opt-in only. These pages speak to the real candidate backend through each SPA's dev same-origin
// proxy. No page.route()/context.route() double is installed anywhere in this file.
test.skip(
  process.env.I0205_REAL_UI !== "1",
  "Set I0205_REAL_UI=1 via scripts/test-i0205-eligibility-browser.sh",
);
test.describe.configure({ mode: "serial" });

const state = {
  contexts: [],
  contextByName: {},
  pages: {},
  observedWrites: [],
  userWebUrl: "",
  adminWebUrl: "",
  screenshotDir: "",
  password: "",
  manifest: null,
  ids: {},
};

function validateManifest(manifest) {
  for (const role of ["student", "teacherA", "teacherB", "admin"]) {
    const account = manifest.accounts?.[role];
    requireUuid(account?.accountId, `${role} accountId`);
    if (typeof account.email !== "string" || !account.email.includes("@")) {
      throw new Error(`${role} email is missing from the seed manifest`);
    }
  }
  const course = manifest.publishedCourse;
  for (const key of ["courseId", "contentId", "sectionId", "materialId", "materialVersionId"]) {
    requireUuid(course?.[key], `publishedCourse.${key}`);
  }
  return manifest;
}

const pendingObservedWrites = new Set();

function observeWrites(page) {
  page.on("request", (request) => {
    const url = new URL(request.url());
    if (request.method() === "GET" || !url.pathname.startsWith("/api/v1/")) return;
    const task = request
      .allHeaders()
      .then((headers) => {
        state.observedWrites.push({
          method: request.method(),
          path: url.pathname,
          origin: headers.origin,
          requestOrigin: url.origin,
          hasCsrfHeader: Boolean(headers["x-csrf-token"]),
        });
      })
      .finally(() => pendingObservedWrites.delete(task));
    pendingObservedWrites.add(task);
  });
}

async function openAccountContext(browser, name) {
  const context = await newContext(browser, state.contexts);
  state.contextByName[name] = context;
  state.pages[name] = await context.newPage();
  observeWrites(state.pages[name]);
}

async function createReviewMaintenance() {
  const accounts = state.manifest.accounts;
  const { teacherA, teacherB, admin } = state.pages;
  const created = await okApi(teacherA, "/courses", {
    method: "POST",
    body: {
      name: `I0205 Review ${state.manifest.tag}`,
      intro: "Synthetic course for maintenance acceptance.",
    },
  });
  requireUuid(created.courseId, "created.courseId");
  const submitted = await okApi(teacherA, `/courses/${created.courseId}/review-requests`, {
    method: "POST",
    body: {
      type: "FIRST_PUBLISH",
      draftRevision: created.draftRevision,
      note: "Synthetic first publication review.",
    },
  });
  expect(submitted.status).toBe("OPEN");
  const decided = await okApi(admin, `/review-requests/${submitted.requestId}/decisions`, {
    method: "POST",
    body: {
      decision: "REJECT",
      reason: "Synthetic changes required.",
      requireModification: true,
      modificationRequirement: "Add the missing learning objective before resubmission.",
    },
  });
  expect(decided.status).toBe("REJECTED");
  requireUuid(decided.maintenanceItemId, "maintenanceItemId");
  const added = await okApi(admin, `/courses/${created.courseId}/maintainers`, {
    method: "PUT",
    body: { add: [accounts.teacherB.accountId], remove: [] },
  });
  expect(added.maintainers.map((entry) => entry.accountId)).toEqual(
    expect.arrayContaining([accounts.teacherA.accountId, accounts.teacherB.accountId]),
  );
  const initialA = await waitForNotification(
    teacherA,
    (item) =>
      item.subjectType === "COURSE_MAINTENANCE_ITEM" &&
      item.subjectId === decided.maintenanceItemId &&
      item.eventType === "COURSE_POOL_AVAILABLE",
    { label: "teacher A shared pool notice" },
  );
  expect(initialA.readAt).toBeNull();
  await waitForNotification(
    teacherB,
    (item) =>
      item.subjectType === "COURSE_MAINTENANCE_ITEM" &&
      item.subjectId === decided.maintenanceItemId &&
      item.eventType === "COURSE_POOL_AVAILABLE",
    { label: "teacher B added to shared pool" },
  );
  const item = await okApi(teacherA, `/maintenance-items/${decided.maintenanceItemId}`);
  expect(item.status).toBe("OPEN");
  expect(item.disposition).toBe("SHARED_POOL");
  expect(item.allowedActions).toContain("CLAIM");
  const claimed = await maintenanceAction(teacherA, item.itemId, {
    action: "CLAIM",
    expectedRevision: item.revision,
  });
  expect(claimed.assignee?.accountId).toBe(accounts.teacherA.accountId);
  expect(claimed.disposition).toBe("ASSIGNED");
  state.ids.reviewCourseId = created.courseId;
  state.ids.itemId = decided.maintenanceItemId;
}

async function submitAssignedFeedback() {
  const accounts = state.manifest.accounts;
  const { student } = state.pages;
  const feedback = await okApi(student, "/feedbacks", {
    method: "POST",
    headers: { "Idempotency-Key": crypto.randomUUID() },
    body: {
      targetType: "material",
      targetId: state.manifest.publishedCourse.materialVersionId,
      type: "material_content",
      description: "Synthetic material correction request for acceptance.",
    },
  });
  expect(feedback.stage).toBe("pending");
  expect(feedback.revision).toBe(1);
  expect(feedback.assignee?.id).toBe(accounts.teacherA.accountId);
  expect(feedback.transferReason).toBeNull();
  state.ids.feedbackId = feedback.feedbackId;
}

async function requestOldAndNewTransfers() {
  const accounts = state.manifest.accounts;
  const { teacherA, teacherB } = state.pages;
  const itemId = state.ids.itemId;
  const item = await okApi(teacherA, `/maintenance-items/${itemId}`);
  const first = await maintenanceAction(teacherA, itemId, {
    action: "REQUEST_TRANSFER",
    expectedRevision: item.revision,
    targetAccountId: accounts.teacherB.accountId,
  });
  const oldTransferId = requireUuid(first.pendingTransfer?.transferId, "oldTransferId");
  const withdrawn = await maintenanceAction(teacherA, itemId, {
    action: "WITHDRAW_TRANSFER",
    expectedRevision: first.revision,
    transferId: oldTransferId,
  });
  expect(withdrawn.pendingTransfer).toBeNull();
  expect(withdrawn.assignee?.accountId).toBe(accounts.teacherA.accountId);
  await teacherA.waitForTimeout(30);
  const second = await maintenanceAction(teacherA, itemId, {
    action: "REQUEST_TRANSFER",
    expectedRevision: withdrawn.revision,
    targetAccountId: accounts.teacherB.accountId,
  });
  const newTransferId = requireUuid(second.pendingTransfer?.transferId, "newTransferId");
  expect(newTransferId).not.toBe(oldTransferId);
  const oldNotice = await waitForNotification(
    teacherB,
    (entry) =>
      entry.subjectType === "COURSE_MAINTENANCE_ITEM" &&
      entry.subjectId === itemId &&
      entry.eventType === "COURSE_TRANSFER_REQUESTED" &&
      entry.transferId === oldTransferId,
    { label: "old transfer notice" },
  );
  const newNotice = await waitForNotification(
    teacherB,
    (entry) =>
      entry.subjectType === "COURSE_MAINTENANCE_ITEM" &&
      entry.subjectId === itemId &&
      entry.eventType === "COURSE_TRANSFER_REQUESTED" &&
      entry.transferId === newTransferId,
    { label: "new transfer notice" },
  );
  expect(oldNotice.readAt).toBeNull();
  expect(newNotice.readAt).toBeNull();
  state.ids.oldTransferId = oldTransferId;
  state.ids.newTransferId = newTransferId;
  state.ids.oldNotice = oldNotice;
  state.ids.newNotice = newNotice;
}

async function verifyOldInvitationFails() {
  const { teacherB } = state.pages;
  const { itemId, oldTransferId, newTransferId, oldNotice } = state.ids;
  const unreadBefore = await unreadCount(teacherB);
  await openNotificationsPage(teacherB, state.userWebUrl);
  await expectMenuUnreadCount(teacherB, unreadBefore);
  await screenshot(teacherB, state.screenshotDir, "user-web-notifications-desktop.png");
  await openNotificationSource(
    teacherB,
    state.userWebUrl,
    oldNotice.notificationId,
    "查看课程维护事项",
  );
  const oldUrl = new RegExp(`/teacher/maintenance/${itemId}\\?transferId=${oldTransferId}$`, "u");
  const staleText = "原邀请已失效，不能接受或拒绝该移交请求。";
  await expect(teacherB).toHaveURL(oldUrl);
  await expect(teacherB.getByRole("heading", { name: "课程维护详情" })).toBeVisible();
  await expect(teacherB.getByText(staleText)).toBeVisible();
  await expect(teacherB.getByRole("button", { name: "接受移交" })).toHaveCount(0);
  await expect(teacherB.getByRole("button", { name: "拒绝移交" })).toHaveCount(0);
  await teacherB.reload();
  await expect(teacherB).toHaveURL(oldUrl);
  await expect(teacherB.getByText(staleText)).toBeVisible();
  await screenshot(
    teacherB,
    state.screenshotDir,
    "user-web-maintenance-old-invitation-desktop.png",
  );
  const pending = await okApi(teacherB, `/maintenance-items/${itemId}`);
  expect(pending.pendingTransfer?.transferId).toBe(newTransferId);
  const staleAttempt = await api(teacherB, `/maintenance-items/${itemId}/actions`, {
    method: "POST",
    headers: { "Idempotency-Key": crypto.randomUUID() },
    body: {
      action: "ACCEPT_TRANSFER",
      expectedRevision: pending.revision,
      transferId: oldTransferId,
    },
  });
  expect(staleAttempt.status).toBe(409);
  expect(staleAttempt.body.code).toBe("TRANSFER_NOT_PENDING");
  const afterStale = await okApi(teacherB, `/maintenance-items/${itemId}`);
  expect(afterStale.pendingTransfer?.transferId).toBe(newTransferId);
  expect(afterStale.assignee?.accountId).toBe(state.manifest.accounts.teacherA.accountId);
  await expect.poll(() => unreadCount(teacherB)).toBe(unreadBefore - 1);
}

async function acceptNewTransferAndReclaim() {
  const accounts = state.manifest.accounts;
  const { teacherA, teacherB } = state.pages;
  const { itemId, newTransferId, newNotice, feedbackId } = state.ids;
  await openNotificationSource(
    teacherB,
    state.userWebUrl,
    newNotice.notificationId,
    "查看课程维护事项",
  );
  const newUrl = new RegExp(`/teacher/maintenance/${itemId}\\?transferId=${newTransferId}$`, "u");
  await expect(teacherB).toHaveURL(newUrl);
  await teacherB.reload();
  await expect(teacherB).toHaveURL(newUrl);
  const accept = teacherB.getByRole("button", { name: "接受移交" });
  await expect(accept).toBeVisible();
  await screenshot(
    teacherB,
    state.screenshotDir,
    "user-web-maintenance-new-invitation-desktop.png",
  );
  await accept.click();
  await expectDetailValue(teacherB, "当前负责人", accounts.teacherB.displayName);
  await expect
    .poll(
      async () => {
        const current = await okApi(teacherB, `/maintenance-items/${itemId}`);
        return [current.assignee?.accountId ?? null, current.pendingTransfer];
      },
      { timeout: 30_000 },
    )
    .toEqual([accounts.teacherB.accountId, null]);
  const accepted = await okApi(teacherB, `/maintenance-items/${itemId}`);
  const returned = await maintenanceAction(teacherB, itemId, {
    action: "RETURN_TO_POOL",
    expectedRevision: accepted.revision,
  });
  expect(returned.disposition).toBe("SHARED_POOL");
  expect(returned.assignee).toBeNull();
  const pooled = await okApi(teacherA, `/maintenance-items/${itemId}`);
  expect(pooled.allowedActions).toContain("CLAIM");
  const reclaimed = await maintenanceAction(teacherA, itemId, {
    action: "CLAIM",
    expectedRevision: pooled.revision,
  });
  expect(reclaimed.assignee?.accountId).toBe(accounts.teacherA.accountId);
  const progressed = await maintenanceAction(teacherA, itemId, {
    action: "UPDATE_PROGRESS",
    expectedRevision: reclaimed.revision,
    progress: "Reviewed the requested course changes.",
  });
  expect(progressed.progress).toBe("Reviewed the requested course changes.");
  const handlerView = await okApi(teacherA, `/feedbacks/${feedbackId}`);
  expect(handlerView.stage).toBe("pending");
  expect(handlerView.assignee?.id).toBe(accounts.teacherA.accountId);
}

async function disableAssignedTeacherThroughUi() {
  const accounts = state.manifest.accounts;
  const { teacherA, admin } = state.pages;
  const { itemId, feedbackId } = state.ids;
  const removed = await okApi(admin, `/courses/${state.ids.reviewCourseId}/maintainers`, {
    method: "PUT",
    body: { add: [], remove: [accounts.teacherB.accountId] },
  });
  expect(removed.maintainers.map((entry) => entry.accountId)).not.toContain(
    accounts.teacherB.accountId,
  );
  expect(removed.maintainers.map((entry) => entry.accountId)).toContain(
    accounts.teacherA.accountId,
  );
  const before = await notifications(admin);
  const beforeIds = before.items.map((entry) => entry.notificationId);
  expect((await okApi(teacherA, "/account/session")).accountId).toBe(accounts.teacherA.accountId);
  await admin.goto(`${state.adminWebUrl}/accounts/${accounts.teacherA.accountId}`);
  await expect(admin.getByRole("heading", { name: "账号详情" })).toBeVisible();
  await expectDetailValue(admin, "账号状态", "已启用");
  await admin
    .getByLabel("变更原因（可选，1—500 字）")
    .fill("Synthetic disable for eligibility handoff.");
  await admin.getByRole("button", { name: "停用账号" }).click();
  await expectDetailValue(admin, "账号状态", "已停用");
  await screenshot(admin, state.screenshotDir, "admin-web-account-disabled-desktop.png");
  await expect
    .poll(
      async () => {
        const current = await okApi(admin, `/maintenance-items/${itemId}`);
        return [current.assignee?.accountId ?? null, current.disposition];
      },
      { timeout: 30_000 },
    )
    .toEqual([null, "ADMIN_PENDING"]);
  await expect
    .poll(
      async () => {
        const detail = await okApi(admin, `/feedbacks/${feedbackId}`);
        return [detail.assignee, detail.transferReason, detail.stage];
      },
      { timeout: 30_000 },
    )
    .toEqual([null, "NO_ELIGIBLE_MAINTAINER", "pending"]);
  await expect
    .poll(async () => (await api(teacherA, "/account/session")).status, { timeout: 15_000 })
    .toBe(401);
  const courseFallback = await waitForNotification(
    admin,
    (entry) =>
      entry.subjectType === "COURSE_MAINTENANCE_ITEM" &&
      entry.subjectId === itemId &&
      entry.eventType === "COURSE_ADMIN_FALLBACK",
    { excludeIds: beforeIds, label: "maintenance admin fallback" },
  );
  const feedbackFallback = await waitForNotification(
    admin,
    (entry) =>
      entry.subjectType === "FEEDBACK" &&
      entry.subjectId === feedbackId &&
      entry.eventType === "FEEDBACK_ADMIN_FALLBACK",
    { excludeIds: beforeIds, label: "feedback admin fallback" },
  );
  state.ids.courseFallbackId = courseFallback.notificationId;
  state.ids.feedbackFallbackId = feedbackFallback.notificationId;
  expect(courseFallback.readAt).toBeNull();
  expect(feedbackFallback.readAt).toBeNull();
}

async function verifyAdminNotificationMarkingAndFallback() {
  const accounts = state.manifest.accounts;
  const { teacherA, teacherB, admin } = state.pages;
  const { itemId, courseFallbackId, feedbackFallbackId } = state.ids;
  const unread = await unreadCount(admin);
  expect(unread).toBeGreaterThanOrEqual(2);
  await openNotificationsPage(admin, state.adminWebUrl);
  await expectMenuUnreadCount(admin, unread);
  await expect(admin.getByText("有课程维护事项等待管理员处理")).toBeVisible();
  await expect(admin.getByText("有一条资料内容反馈交由管理员处理")).toBeVisible();
  await screenshot(admin, state.screenshotDir, "admin-web-notifications-fallback-desktop.png");
  const noCsrf = await api(admin, `/notifications/${feedbackFallbackId}/read`, {
    method: "POST",
    sendCsrf: false,
  });
  expect(noCsrf.status).toBe(403);
  expect(noCsrf.body.code).toBe("CSRF_INVALID");
  expect(await unreadCount(admin)).toBe(unread);
  const listed = await notifications(admin);
  const index = listed.items.findIndex((entry) => entry.notificationId === feedbackFallbackId);
  expect(index).toBeGreaterThanOrEqual(0);
  expect(listed.items[index].readAt).toBeNull();
  const row = admin.locator(".notification-item").nth(index);
  await expect(row.locator(".notification-summary")).toHaveText(listed.items[index].summary);
  await row.getByRole("button", { name: "查看反馈详情" }).click();
  await expect(admin).toHaveURL(new RegExp(`/feedback/${state.ids.feedbackId}$`, "u"));
  await openNotificationsFromMenu(admin, unread - 1);
  await expect(row).toHaveAttribute("data-read", "true");
  await expectMenuUnreadCount(admin, unread - 1);
  expect(await unreadCount(admin)).toBe(unread - 1);
  const firstRead = await okApi(admin, `/notifications/${feedbackFallbackId}/read`, {
    method: "POST",
  });
  const repeated = await okApi(admin, `/notifications/${feedbackFallbackId}/read`, {
    method: "POST",
  });
  expect(repeated.readAt).toBe(firstRead.readAt);
  await teacherA.goto(`${state.userWebUrl}/notifications`);
  await expect(teacherA).toHaveURL(/\/login(?:\?|$)/u);
  await expect(teacherA.getByRole("heading", { name: "登录", level: 1 })).toBeVisible();
  await openNotificationSource(admin, state.adminWebUrl, courseFallbackId, "查看课程维护事项");
  await expect(admin).toHaveURL(new RegExp(`/maintenance/${itemId}$`, "u"));
  await expect(admin.getByRole("heading", { name: "课程维护详情" })).toBeVisible();
  await expectDetailValue(admin, "归属", "管理员兜底");
  await expectDetailValue(admin, "当前负责人", "暂无负责人");
  await admin.reload();
  await expect(admin).toHaveURL(new RegExp(`/maintenance/${itemId}$`, "u"));
  await expectDetailValue(admin, "归属", "管理员兜底");
  await screenshot(admin, state.screenshotDir, "admin-web-maintenance-fallback-desktop.png");
  const assign = admin.getByLabel("指派教师");
  await expect(assign).toBeVisible();
  await assign.selectOption(accounts.teacherB.accountId);
  await admin.getByRole("button", { name: "指派教师", exact: true }).click();
  await expectDetailValue(admin, "当前负责人", accounts.teacherB.displayName);
  await expect
    .poll(
      async () => {
        const current = await okApi(admin, `/maintenance-items/${itemId}`);
        return current.assignee?.accountId ?? null;
      },
      { timeout: 30_000 },
    )
    .toBe(accounts.teacherB.accountId);
  const assignmentNotice = await waitForNotification(
    teacherB,
    (entry) =>
      entry.subjectType === "COURSE_MAINTENANCE_ITEM" &&
      entry.subjectId === itemId &&
      entry.eventType === "COURSE_ASSIGNED",
    { label: "teacher B fallback assignment" },
  );
  expect(assignmentNotice.readAt).toBeNull();
  const bUnread = await unreadCount(teacherB);
  await openNotificationsPage(teacherB, state.userWebUrl);
  await expectMenuUnreadCount(teacherB, bUnread);
  await expect(teacherB.getByText("有课程维护事项已指派给你")).toBeVisible();
}

async function completeAdminFallbackFirstRound(firstResult, firstBasis) {
  const accounts = state.manifest.accounts;
  const { admin } = state.pages;
  const feedbackId = state.ids.feedbackId;
  await openNotificationSource(
    admin,
    state.adminWebUrl,
    state.ids.feedbackFallbackId,
    "查看反馈详情",
  );
  await expect(admin).toHaveURL(new RegExp(`/feedback/${feedbackId}$`, "u"));
  await expect(admin.getByRole("heading", { name: "反馈详情", level: 2 })).toBeVisible();
  await expectDetailValue(admin, "当前处理人", "未分派");
  await expectDetailValue(admin, "转派原因", "NO_ELIGIBLE_MAINTAINER");
  await screenshot(admin, state.screenshotDir, "admin-web-feedback-fallback-desktop.png");
  await admin.reload();
  await expect(admin).toHaveURL(new RegExp(`/feedback/${feedbackId}$`, "u"));
  await expect(admin.getByRole("heading", { name: "反馈详情", level: 2 })).toBeVisible();
  await admin.getByLabel("分派操作").selectOption("take_over");
  await admin
    .getByLabel("分派原因")
    .fill("Original teacher disabled; administrator fallback takeover.");
  await admin.getByRole("button", { name: "提交分派" }).click();
  await expectDetailValue(admin, "当前处理人", accounts.admin.displayName);
  await admin.getByRole("button", { name: "受理反馈" }).click();
  await expectDetailValue(admin, "阶段", "处理中");
  await admin.getByLabel("结论结果").fill(firstResult);
  await admin.getByLabel("结论依据").fill(firstBasis);
  await admin.getByRole("button", { name: "提交结论" }).click();
  await expectDetailValue(admin, "阶段", "已回复");
  await expect(admin.getByText(firstResult)).toBeVisible();
  await admin.reload();
  await expect(admin).toHaveURL(new RegExp(`/feedback/${feedbackId}$`, "u"));
  await expect(admin.getByText(firstResult)).toBeVisible();
  await screenshot(admin, state.screenshotDir, "admin-web-feedback-replied-desktop.png");
}

async function studentOpensFirstReplyAndDisputes(firstResult, disputeReason) {
  const { student } = state.pages;
  const feedbackId = state.ids.feedbackId;
  const firstReply = await waitForNotification(
    student,
    (entry) =>
      entry.subjectType === "FEEDBACK" &&
      entry.subjectId === feedbackId &&
      entry.eventType === "FEEDBACK_REPLIED",
    { label: "student first reply" },
  );
  expect(firstReply.readAt).toBeNull();
  const unread = await unreadCount(student);
  expect(unread).toBeGreaterThanOrEqual(1);
  await openNotificationsPage(student, state.userWebUrl);
  await expectMenuUnreadCount(student, unread);
  await screenshot(student, state.screenshotDir, "user-web-notifications-reply-desktop.png");
  await openNotificationSource(
    student,
    state.userWebUrl,
    firstReply.notificationId,
    "查看反馈详情",
  );
  await expect(student).toHaveURL(new RegExp(`/feedback/${feedbackId}$`, "u"));
  await expect(student.getByRole("heading", { name: "反馈详情", level: 1 })).toBeVisible();
  await student.reload();
  await expect(student).toHaveURL(new RegExp(`/feedback/${feedbackId}$`, "u"));
  await expectDetailValue(student, "阶段", "已回复");
  await expect(student.getByText(firstResult)).toBeVisible();
  await expect(student.getByRole("heading", { name: "提出异议" })).toBeVisible();
  await screenshot(student, state.screenshotDir, "user-web-feedback-decision-desktop.png");
  await student.getByLabel("异议说明（最多 1000 字）").fill(disputeReason);
  await student.getByRole("button", { name: "提交异议" }).click();
  await expect(student.getByText("已提交异议。")).toBeVisible();
  await expect
    .poll(
      async () => {
        const detail = await okApi(student, `/feedbacks/${feedbackId}`);
        return [detail.stage, detail.assignee];
      },
      { timeout: 30_000 },
    )
    .toEqual(["in_progress", null]);
  await expect(student.getByText(disputeReason)).toBeVisible();
  await screenshot(student, state.screenshotDir, "user-web-feedback-disputed-desktop.png");
  state.ids.firstReplyId = firstReply.notificationId;
}

async function adminHandlesDisputeAndConcludes(finalResult, finalBasis) {
  const accounts = state.manifest.accounts;
  const { admin } = state.pages;
  const feedbackId = state.ids.feedbackId;
  const disputeNotice = await waitForNotification(
    admin,
    (entry) =>
      entry.subjectType === "FEEDBACK" &&
      entry.subjectId === feedbackId &&
      entry.eventType === "FEEDBACK_DISPUTED",
    { label: "admin dispute notice" },
  );
  await openNotificationSource(
    admin,
    state.adminWebUrl,
    disputeNotice.notificationId,
    "查看反馈详情",
  );
  await expect(admin).toHaveURL(new RegExp(`/feedback/${feedbackId}$`, "u"));
  await expect(admin.getByRole("heading", { name: "反馈详情", level: 2 })).toBeVisible();
  await expectDetailValue(admin, "阶段", "处理中");
  await expectDetailValue(admin, "当前处理人", "未分派");
  await expectDetailValue(admin, "转派原因", "DISPUTE_ESCALATED");
  await admin.getByLabel("分派操作").selectOption("take_over");
  await admin.getByLabel("分派原因").fill("Disputed decision requires administrator review.");
  await admin.getByRole("button", { name: "提交分派" }).click();
  await expectDetailValue(admin, "当前处理人", accounts.admin.displayName);
  await admin.getByLabel("结论结果").fill(finalResult);
  await admin.getByLabel("结论依据").fill(finalBasis);
  await admin.getByRole("button", { name: "提交结论" }).click();
  await expectDetailValue(admin, "阶段", "已回复");
  await expect(admin.getByText(finalResult)).toBeVisible();
  await screenshot(admin, state.screenshotDir, "admin-web-feedback-final-desktop.png");
}

async function studentOpensFinalReply(finalResult, disputeReason) {
  const { student } = state.pages;
  const feedbackId = state.ids.feedbackId;
  const finalReply = await waitForNotification(
    student,
    (entry) =>
      entry.subjectType === "FEEDBACK" &&
      entry.subjectId === feedbackId &&
      entry.eventType === "FEEDBACK_REPLIED",
    { excludeIds: [state.ids.firstReplyId], label: "student final reply" },
  );
  expect(finalReply.readAt).toBeNull();
  const unread = await unreadCount(student);
  expect(unread).toBeGreaterThanOrEqual(1);
  await openNotificationsPage(student, state.userWebUrl);
  await expectMenuUnreadCount(student, unread);
  await openNotificationSource(
    student,
    state.userWebUrl,
    finalReply.notificationId,
    "查看反馈详情",
  );
  await expect(student).toHaveURL(new RegExp(`/feedback/${feedbackId}$`, "u"));
  await student.reload();
  await expect(student).toHaveURL(new RegExp(`/feedback/${feedbackId}$`, "u"));
  await expectDetailValue(student, "阶段", "已回复");
  await expect(student.getByText(finalResult)).toBeVisible();
  await expect(student.getByText(disputeReason)).toBeVisible();
  await screenshot(student, state.screenshotDir, "user-web-feedback-final-desktop.png");
  await expect.poll(() => unreadCount(student)).toBe(0);
}

async function verifyRoleGuardsAndCaptureMobile() {
  const { student, teacherB, admin } = state.pages;
  const { itemId, feedbackId } = state.ids;
  const teacherHeader = await teacherB.evaluate(() => {
    const nav = document.querySelector(".site-navigation");
    const bar = document.querySelector(".account-bar");
    const lastLink = nav ? [...nav.querySelectorAll(".site-navigation-link")].at(-1) : null;
    if (!nav || !bar || !lastLink) return null;
    return {
      navFits: nav.scrollWidth <= nav.clientWidth,
      gap: lastLink.getBoundingClientRect().right - bar.getBoundingClientRect().left,
    };
  });
  expect(teacherHeader).not.toBeNull();
  expect(teacherHeader.navFits).toBe(true);
  expect(teacherHeader.gap).toBeLessThanOrEqual(0);
  await student.goto(`${state.userWebUrl}/teacher`);
  await expect(student).toHaveURL(/\/forbidden$/u);
  const forbidden = student.getByRole("heading", { name: "当前账号无法访问此页面" });
  await expect(forbidden).toBeVisible();
  await student.goto(`${state.userWebUrl}/teacher/maintenance/${itemId}`);
  await expect(student.getByRole("heading", { name: "课程维护详情" })).toBeVisible();
  await expect(student.getByText("该事项已失效或你暂无访问权限")).toBeVisible();
  await expect(student.getByRole("button", { name: "接手事项" })).toHaveCount(0);
  await teacherB.goto(`${state.userWebUrl}/feedback/${feedbackId}`);
  await expect(teacherB.getByRole("heading", { name: "反馈详情", level: 1 })).toBeVisible();
  await expect(teacherB.getByText("该事项已失效或你暂无访问权限")).toBeVisible();
  await student.setViewportSize({ width: 390, height: 844 });
  await student.goto(`${state.userWebUrl}/feedback/${feedbackId}`);
  await expect(student.getByRole("heading", { name: "反馈详情", level: 1 })).toBeVisible();
  await screenshot(student, state.screenshotDir, "user-web-feedback-mobile-390.png");
  await teacherB.setViewportSize({ width: 390, height: 844 });
  await openNotificationsPage(teacherB, state.userWebUrl);
  await screenshot(teacherB, state.screenshotDir, "user-web-notifications-mobile-390.png");
  await teacherB.goto(`${state.userWebUrl}/teacher/maintenance/${itemId}`);
  await expect(teacherB.getByRole("heading", { name: "课程维护详情" })).toBeVisible();
  await screenshot(teacherB, state.screenshotDir, "user-web-maintenance-mobile-390.png");
  await admin.setViewportSize({ width: 390, height: 844 });
  await openNotificationsPage(admin, state.adminWebUrl);
  await screenshot(admin, state.screenshotDir, "admin-web-notifications-mobile-390.png");
  await admin.goto(`${state.adminWebUrl}/feedback/${feedbackId}`);
  await expect(admin.getByRole("heading", { name: "反馈详情", level: 2 })).toBeVisible();
  await screenshot(admin, state.screenshotDir, "admin-web-feedback-mobile-390.png");
  await Promise.allSettled(pendingObservedWrites);
  const userWrites = state.observedWrites.filter(
    (entry) => entry.requestOrigin === state.userWebUrl && entry.origin === state.userWebUrl,
  );
  const adminWrites = state.observedWrites.filter(
    (entry) => entry.requestOrigin === state.adminWebUrl && entry.origin === state.adminWebUrl,
  );
  expect(userWrites.some((entry) => entry.hasCsrfHeader)).toBe(true);
  expect(adminWrites.some((entry) => entry.hasCsrfHeader)).toBe(true);
}

test.beforeAll(async ({ browser }) => {
  state.userWebUrl = loopbackBaseUrl("I0205_USER_WEB_URL");
  state.adminWebUrl = loopbackBaseUrl("I0205_ADMIN_WEB_URL");
  state.screenshotDir = envRequired("I0205_SCREENSHOT_DIR");
  state.password = envRequired("I0205_SYNTHETIC_PASSWORD");
  const manifestPath = envRequired("I0205_SEED_MANIFEST");
  state.manifest = validateManifest(JSON.parse(readFileSync(manifestPath, "utf8")));
  mkdirSync(state.screenshotDir, { recursive: true });
  for (const name of ["student", "teacherA", "teacherB", "admin"]) {
    await openAccountContext(browser, name);
  }
});

test.afterAll(async () => {
  for (const context of state.contexts) {
    await context.close();
  }
});

test("signs in all roles through real bootstrap and guards", async ({ browser }) => {
  const accounts = state.manifest.accounts;
  const { student, teacherA, teacherB, admin } = state.pages;
  await loginUser(student, state.userWebUrl, accounts.student.email, state.password);
  await loginUser(teacherA, state.userWebUrl, accounts.teacherA.email, state.password);
  await loginUser(teacherB, state.userWebUrl, accounts.teacherB.email, state.password);
  await loginAdmin(admin, state.adminWebUrl, accounts.admin.email, state.password);
  for (const name of ["student", "teacherA", "teacherB", "admin"]) {
    await assertSignedInCookies(state.contextByName[name]);
    const identity = await okApi(state.pages[name], "/account/session");
    expect(identity.accountId).toBe(accounts[name].accountId);
  }
  expect((await okApi(student, "/account/session")).accessLevel).toBe("STUDENT");
  expect((await okApi(teacherA, "/account/session")).accessLevel).toBe("TEACHER");
  expect((await okApi(admin, "/account/session")).accessLevel).toBe("ADMIN");
  expect(await unreadCount(admin)).toBe(0);
  const blockedContext = await newContext(browser, state.contexts);
  const blockedPage = await blockedContext.newPage();
  await attemptAdminSignIn(blockedPage, state.adminWebUrl, accounts.teacherB.email, state.password);
});

test("creates live review maintenance item and assigned feedback", async () => {
  await createReviewMaintenance();
  await submitAssignedFeedback();
});

test("old transfer invitation fails while new invitation works", async () => {
  await requestOldAndNewTransfers();
  await verifyOldInvitationFails();
  await acceptNewTransferAndReclaim();
});

test("disables assigned teacher A and verifies async admin fallback", async () => {
  await disableAssignedTeacherThroughUi();
  await verifyAdminNotificationMarkingAndFallback();
});

test("walks admin fallback decision and student dispute through UI", async () => {
  const firstResult = "Material reference fixed in the next revision.";
  const firstBasis = "The example value was checked against the source document.";
  const disputeReason = "The correction does not update the course reference; please review again.";
  const finalResult = "Final decision: the material reference and course link are both updated.";
  const finalBasis = "The disputed reference was rechecked by the administrator.";
  await completeAdminFallbackFirstRound(firstResult, firstBasis);
  await studentOpensFirstReplyAndDisputes(firstResult, disputeReason);
  await adminHandlesDisputeAndConcludes(finalResult, finalBasis);
  await studentOpensFinalReply(finalResult, disputeReason);
});

test("preserves route guards and captures mobile 390px evidence", async () => {
  await verifyRoleGuardsAndCaptureMobile();
});
