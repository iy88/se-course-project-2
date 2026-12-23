import { expectBackHeading } from "../../../e2e/support/back-heading.mjs";
import { expect, test } from "@playwright/test";
import { createAccountDouble } from "./support/fake-account-api.mjs";
import { USER_ACTIVITY_IDS, createUserActivityDouble } from "./support/fake-activity-api.mjs";

async function setup(page, { email = "teacher@example.test", displayName } = {}) {
  const account = createAccountDouble({ displayName });
  account.signInAs(email);
  const activity = createUserActivityDouble({ accountState: account.state });
  await account.attach(page);
  await activity.attach(page);
  return { account, activity };
}

function accountMenuTrigger(page) {
  return page.getByRole("button", { name: /^账号菜单/ });
}

function headerNotificationLink(page) {
  return page.locator(".account-popover").getByRole("link", { name: /站内通知/ });
}

async function expectMenuUnreadCount(page, count) {
  const trigger = accountMenuTrigger(page);
  await trigger.press("Enter");
  if (count > 0) {
    await expect(headerNotificationLink(page)).toContainText(`未读 ${count} 条`);
  } else {
    await expect(headerNotificationLink(page)).toHaveText("站内通知");
  }
  await trigger.press("Escape");
}

test.describe("通知标读操作", () => {
  test("仅显示本人通知，支持未读筛选、分页与刷新", async ({ page }) => {
    const { activity } = await setup(page);
    await page.goto("/notifications");
    await expect(page.getByRole("heading", { name: "站内通知", level: 1 })).toBeVisible();
    await expectMenuUnreadCount(page, 4);
    await expect(page.locator(".notification-item")).toHaveCount(5);
    await expect(page.locator(".notification-item").first()).toContainText(
      "收到课程维护事项移交请求",
    );
    await expect(page.locator(".notification-item").first()).toContainText("课程维护事项");
    const unknown = page.locator(".notification-item").filter({ hasText: "未来通知类型" });
    await expect(unknown.getByRole("button", { name: /^查看/ })).toHaveCount(0);
    await expect(page.getByRole("button", { name: "标为已读", exact: true })).toHaveCount(0);

    await page.getByRole("button", { name: "仅看未读" }).click();
    await expect.poll(() => activity.state.notificationRequests.at(-1)?.unreadOnly).toBe("true");
    await expect(page.locator(".notification-item")).toHaveCount(4);
    await page.getByRole("button", { name: "仅看未读" }).click();
    await expect.poll(() => activity.state.notificationRequests.at(-1)?.unreadOnly).toBe("false");

    await unknown.click();
    await expect(unknown).toHaveAttribute("data-read", "true");
    await expectMenuUnreadCount(page, 3);
    await page.getByRole("button", { name: "刷新" }).click();
    await expect
      .poll(() => activity.state.notificationRequests.at(-1))
      .toMatchObject({ page: "1" });
  });
});

test("来源权限独立：失效来源显示统一提示且可返回通知中心", async ({ page }) => {
  const { activity } = await setup(page);
  const missingFeedbackId = "dddddddd-2222-4222-8222-000000000099";
  activity.state.notifications.unshift({
    notificationId: "11111111-2222-4222-8222-000000000099",
    subjectType: "FEEDBACK",
    subjectId: missingFeedbackId,
    eventType: "FEEDBACK_REPLIED",
    summary: "你的反馈已回复",
    createdAt: "2026-12-04T22:00:00+08:00",
    readAt: null,
  });
  await page.goto("/notifications");
  const row = page.locator(".notification-item").filter({ hasText: "你的反馈已回复" }).first();
  await row.getByRole("button", { name: "查看反馈详情" }).click();
  await expect(page).toHaveURL(new RegExp(`/feedback/${missingFeedbackId}$`));
  await expect(page.getByRole("alert")).toContainText("该事项已失效或你暂无访问权限");
  await page.getByRole("link", { name: "返回站内通知" }).click();
  await expect(page).toHaveURL(/\/notifications$/);
});

test.describe("来源跳转与深链", () => {
  test("移交来源标读失败可返回重试，原邀请失效时保留原 transferId", async ({ page }) => {
    const { activity } = await setup(page);
    activity.fail("markRead", {
      status: 503,
      code: "DEPENDENCY_UNAVAILABLE",
      message: "通知服务暂不可用。",
      once: true,
    });
    await page.goto("/notifications");
    const transferRow = page
      .locator(".notification-item")
      .filter({ hasText: "收到课程维护事项移交请求" });
    await transferRow.getByRole("button", { name: "查看课程维护事项" }).click();
    await expect(page).toHaveURL(
      new RegExp(
        `/teacher/maintenance/${USER_ACTIVITY_IDS.maintenance.transfer}\\?transferId=${USER_ACTIVITY_IDS.transfers.original}$`,
      ),
    );
    await expect(page.getByRole("heading", { name: "课程维护详情" })).toBeVisible();
    await expect(page.getByText("原邀请已失效")).toBeVisible();
    await expect(page.getByRole("button", { name: "接受移交" })).toHaveCount(0);
    await expect(page.getByRole("button", { name: "拒绝移交" })).toHaveCount(0);
    await expect.poll(() => activity.state.notificationReadCalls.length).toBe(0);
    await expect.poll(() => activity.state.maintenanceActionCalls.length).toBe(0);

    await page.getByRole("link", { name: "返回站内通知" }).click();
    await expect(page).toHaveURL(/\/notifications$/);
    const retryRow = page
      .locator(".notification-item")
      .filter({ hasText: "收到课程维护事项移交请求" });
    await expect(retryRow).toHaveAttribute("data-read", "false");
    await expect(page.getByRole("alert")).toContainText("标为已读服务暂不可用");
    await expectMenuUnreadCount(page, 4);
    await page.getByRole("button", { name: "重试标读" }).click();
    await expect(retryRow).toHaveAttribute("data-read", "true");
    await expect(page.getByRole("alert")).toHaveCount(0);
    await expect.poll(() => activity.state.notificationReadCalls.length).toBe(1);
    await expectMenuUnreadCount(page, 3);

    await retryRow.getByRole("button", { name: "查看课程维护事项" }).click();
    await expect(page).toHaveURL(
      new RegExp(
        `/teacher/maintenance/${USER_ACTIVITY_IDS.maintenance.transfer}\\?transferId=${USER_ACTIVITY_IDS.transfers.original}$`,
      ),
    );
    await page.reload();
    await expect(page).toHaveURL(new RegExp(`transferId=${USER_ACTIVITY_IDS.transfers.original}`));
    await expect(page.getByText("原邀请已失效")).toBeVisible();

    await page.goto(
      `/teacher/maintenance/${USER_ACTIVITY_IDS.maintenance.transfer}?transferId=${USER_ACTIVITY_IDS.transfers.newer}`,
    );
    await expect(page.getByRole("button", { name: "接受移交" })).toBeVisible();
    await expect(page.getByRole("button", { name: "拒绝移交" })).toBeVisible();
    await page.getByRole("button", { name: "接受移交" }).click();
    await expect(page.getByText("已接受移交。")).toBeVisible();
    const lastCall = activity.state.maintenanceActionCalls.at(-1);
    expect(lastCall.body).toMatchObject({
      action: "ACCEPT_TRANSFER",
      expectedRevision: 4,
      transferId: USER_ACTIVITY_IDS.transfers.newer,
    });
    expect(lastCall.idempotencyKey).toBeTruthy();
    await expect(page.locator(".detail").first()).toContainText("示例教师");
    await expect(page.locator(".maintenance-history")).toContainText("接受移交");
  });
});

test.describe("受保护的通知来源", () => {
  test("反馈通知进入提交人可见详情，刷新后深链保持并可提出异议", async ({ page }) => {
    const { activity } = await setup(page, { email: "student@example.test" });
    await page.goto("/notifications");
    const feedbackRow = page
      .locator(".notification-item[data-read='false']")
      .filter({ hasText: "你的反馈已回复" });
    await expect(feedbackRow.getByText("查看反馈详情", { exact: true })).toHaveCount(0);
    const openFeedback = feedbackRow.getByRole("button", { name: /^查看反馈详情/ });
    const defaultBackground = await feedbackRow.evaluate(
      (row) => getComputedStyle(row).backgroundColor,
    );
    await openFeedback.hover();
    await expect(feedbackRow).not.toHaveCSS("background-color", defaultBackground);
    await openFeedback.press("Enter");
    await expect(page).toHaveURL(new RegExp(`/feedback/${USER_ACTIVITY_IDS.feedback}$`));
    await expect(page.getByRole("heading", { name: "反馈详情", level: 1 })).toBeVisible();
    await expect(page.getByText("已核对并修正引用")).toBeVisible();

    await page.reload();
    await expect(page).toHaveURL(new RegExp(`/feedback/${USER_ACTIVITY_IDS.feedback}$`));
    await expect(page.getByText("依据正文与资料第 3 页")).toBeVisible();

    await page.getByLabel(/异议说明/).fill("结论依据不足");
    await page.getByRole("button", { name: "提交异议" }).click();
    await expect(page.getByText("已提交异议。")).toBeVisible();
    expect(activity.state.disputeCalls[0].body).toEqual({ reason: "结论依据不足" });
    await expect(page.getByText("处理中", { exact: true })).toBeVisible();
    await expect(page.getByText("结论依据不足", { exact: true })).toBeVisible();
    await expectBackHeading(page, "返回上一页", "反馈详情", "button");
    await page.getByRole("button", { name: "返回上一页" }).click();
    await expect(page).toHaveURL(/\/notifications$/);
  });
});

test("维护历史翻译系统事件和自动关闭原因，保留人工说明", async ({ page }) => {
  const { activity } = await setup(page);
  const id = USER_ACTIVITY_IDS.maintenance.shared;
  const event = { occurredAt: "2026-12-03T02:00:00Z", actorType: "SYSTEM" };
  activity.state.maintenanceEvents[id] = [
    { ...event, seq: 1, action: "TRANSFER_AUTO_CLOSED", reason: "TARGET_INELIGIBLE" },
    { ...event, seq: 2, action: "FUTURE_ACTION", reason: "FUTURE_REASON" },
    {
      ...event,
      seq: 3,
      actorType: "USER",
      action: "RETURNED_TO_POOL",
      reason: "请先处理 PDF_RENDER。",
    },
  ];
  await page.goto("/teacher/maintenance/" + id);
  const history = page.locator(".maintenance-history");
  await expect(history).toContainText("移交对象已不再具备维护资格");
  await expect(history).toContainText("事项更新");
  await expect(history).toContainText("请先处理 PDF_RENDER。");
  await expect(history).not.toContainText(/TARGET_INELIGIBLE|FUTURE_/);
});

test.describe("课程维护工作台", () => {
  test("课程没有其他合格维护人时说明原因，隐藏移交表单", async ({ page }) => {
    const { activity } = await setup(page);
    const item = activity.state.maintenance[USER_ACTIVITY_IDS.maintenance.shared];
    Object.assign(item, {
      disposition: "ASSIGNED",
      assignee: { accountId: "00000000-0000-4000-8000-000000000002", displayName: "示例教师" },
      allowedActions: ["REQUEST_TRANSFER", "UPDATE_PROGRESS"],
      transferCandidates: [],
    });
    await page.goto(`/teacher/maintenance/${item.itemId}`);
    await expect(page.getByText("本课程暂无其他可接收移交的维护人。")).toBeVisible();
    await expect(page.getByLabel("按邮箱或昵称搜索")).toHaveCount(0);
    await expect(page.getByRole("button", { name: "发起移交" })).toHaveCount(0);
    await expect(page.getByLabel("处理进展")).toBeEnabled();
  });

  test("教师从共享池接手、退回、更新进展、发起/撤回移交并办结", async ({ page }) => {
    const { activity } = await setup(page);
    await page.goto("/teacher/maintenance");
    await expect(page).toHaveURL(/\/teacher\/maintenance$/);
    await expect(page.getByRole("heading", { name: "课程维护", level: 1 })).toBeVisible();
    await expect(page.getByRole("tab", { name: "共享池" })).toHaveAttribute(
      "aria-selected",
      "true",
    );
    const row = page
      .getByRole("table", { name: "维护待办列表" })
      .locator("tbody tr")
      .filter({ hasText: "示例课程 · 共享池" });
    await row.getByRole("button", { name: "查看" }).click();
    await expect(page).toHaveURL(
      new RegExp(`/teacher/maintenance/${USER_ACTIVITY_IDS.maintenance.shared}$`),
    );
    await expect(page.getByText("调整课程目录章节顺序").first()).toBeVisible();

    await page.getByRole("button", { name: "接手事项" }).click();
    await expect(page.locator(".detail").first()).toContainText("示例教师");
    await page.getByRole("button", { name: "退回共享池" }).click();
    await expect(page.locator(".detail").first()).toContainText("暂无负责人");
    await page.getByRole("button", { name: "接手事项" }).click();

    await page.getByLabel("处理进展").fill("已调整章节顺序");
    await page.getByRole("button", { name: "更新进展" }).click();
    await expect(page.locator(".detail").first()).toContainText("已调整章节顺序");
    await expect(page.getByText("进展：已调整章节顺序", { exact: true })).toBeVisible();
    await expect(page.getByText("负责人变更：示例教师 → 示例教师")).toHaveCount(0);
    await expect(page.getByText("负责人变更：无 → 示例教师").first()).toBeVisible();

    const filter = page.getByLabel("按邮箱或昵称搜索");
    const candidates = page.getByLabel("目标维护人");
    await filter.fill("missing@example.test");
    await expect(candidates).toBeDisabled();
    await expect(candidates).toContainText("没有匹配的账号");
    await expect(page.getByRole("button", { name: "发起移交" })).toBeDisabled();
    await filter.fill(" OTHER@EXAMPLE.TEST ");
    await expect(candidates).not.toContainText("00000000-0000");
    await candidates.selectOption({ label: "示例维护教师（other@example.test）" });
    const transfer = page.waitForRequest("**/maintenance-items/*/actions");
    await page.getByRole("button", { name: "发起移交" }).click();
    expect((await transfer).postDataJSON().targetAccountId).toBe(
      "00000000-0000-4000-8000-000000000006",
    );
    await expect(page.locator(".detail").first()).toContainText("移交给 示例维护教师");
    await expect(page.locator(".detail").first()).toContainText("待确认移交");
    await page.getByRole("button", { name: "撤回移交" }).click();
    await expect(page.locator(".detail").first()).not.toContainText("待确认移交");

    await page.getByLabel("办结结论").fill("已修正目录结构");
    await page.getByRole("button", { name: "办结事项" }).click();
    await expect(page.locator(".detail").first()).toContainText("已办结");
    await expect(page.locator(".detail").first()).toContainText("已修正目录结构");
    await expect(page.locator(".maintenance-history")).toContainText("办结事项");
    await expect(page.locator(".maintenance-history")).toContainText("更新进展");

    const calls = activity.state.maintenanceActionCalls;
    expect(calls.map((call) => call.body.action)).toEqual([
      "CLAIM",
      "RETURN_TO_POOL",
      "CLAIM",
      "UPDATE_PROGRESS",
      "REQUEST_TRANSFER",
      "WITHDRAW_TRANSFER",
      "COMPLETE",
    ]);
    expect(calls.every((call) => Boolean(call.idempotencyKey))).toBe(true);
    expect(calls.map((call) => call.body.expectedRevision)).toEqual([2, 3, 4, 5, 6, 7, 8]);
  });
});

test.describe("我的反馈列表", () => {
  test("阶段改用选项卡筛选，刷新为图标按钮", async ({ page }) => {
    const { activity } = await setup(page);
    activity.state.feedbackList.push({
      feedbackId: "dddddddd-2222-4222-8222-000000000002",
      type: "course_metadata",
      stage: "pending",
      revision: 1,
      targetType: "course",
      targetLabel: "待处理的课程反馈",
      updatedAt: "2026-12-03T01:00:00Z",
      handler: null,
    });
    await page.goto("/feedback");
    await expect(page.getByRole("heading", { name: "我的反馈", level: 1 })).toBeVisible();
    await expect(page.getByRole("tab", { name: "全部" })).toHaveAttribute("aria-selected", "true");
    await expect(page.locator(".course-row")).toHaveCount(2);

    await page.getByRole("tab", { name: "待处理" }).click();
    await expect(page.getByRole("tab", { name: "待处理" })).toHaveAttribute(
      "aria-selected",
      "true",
    );
    await expect(page.getByRole("tab", { name: "全部" })).toHaveAttribute("aria-selected", "false");
    await expect(page.locator(".course-row")).toHaveCount(1);
    await expect(page.locator(".course-row")).toContainText("待处理的课程反馈");

    const refresh = page.getByRole("button", { name: "刷新" });
    await expect(refresh).toBeVisible();
    await refresh.click();
    await expect(refresh).toBeEnabled();
    await expect(page.locator(".course-row")).toHaveCount(1);
  });
});

test("切回窗口时同步新通知和未读数", async ({ page }) => {
  const { activity: server } = await setup(page);
  await page.goto("/notifications");
  const cards = page.locator(".notification-item");
  await expect(cards).toHaveCount(5);
  await expectMenuUnreadCount(page, 4);
  await page.evaluate(() => {
    Object.defineProperty(document, "visibilityState", { configurable: true, value: "hidden" });
    document.dispatchEvent(new Event("visibilitychange", { bubbles: true }));
  });
  server.state.notifications.unshift({
    ...server.state.notifications[0],
    notificationId: "12345678-1234-4123-8123-123456789abc",
    createdAt: "2026-12-31T12:00:00+08:00",
    summary: "切回窗口后出现的新通知",
    readAt: null,
  });
  await page.evaluate(() => {
    delete document.visibilityState;
    document.dispatchEvent(new Event("visibilitychange", { bubbles: true }));
  });
  await expect(cards.first()).toContainText("切回窗口后出现的新通知");
  await expectMenuUnreadCount(page, 5);
});
