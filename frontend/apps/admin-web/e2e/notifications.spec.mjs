import { expect, test } from "@playwright/test";
import { mockAdminApi } from "./support/admin-api.mjs";

async function openNotifications(page) {
  const server = await mockAdminApi(page);
  server.signInAs("ADMIN");
  await page.goto("/notifications");
  await expect(page.getByRole("heading", { name: "站内通知", level: 1 })).toBeVisible();
  return server;
}

function headerNotificationLink(page) {
  return page.locator(".app-header").getByRole("link", { name: /站内通知/ });
}

test.describe("管理端站内通知", () => {
  test("本人通知列表、仅未读、批量标记已读与未读数刷新", async ({ page }) => {
    const server = await openNotifications(page);
    await expect(page.locator(".notification-item")).toHaveCount(6);
    await expect(headerNotificationLink(page)).toContainText("5");
    await expect(page.locator(".notification-item").first()).toContainText(
      "收到课程维护事项移交请求",
    );
    await expect(page.locator(".notification-item").first()).toContainText("课程维护事项");

    await page.getByRole("button", { name: "仅看未读" }).click();
    await expect.poll(() => server.state.notificationRequests.at(-1)?.unreadOnly).toBe("true");
    await expect(page.locator(".notification-item")).toHaveCount(5);
    await expect(page.getByRole("button", { name: "标为已读", exact: true })).toHaveCount(0);
    await page.getByRole("button", { name: "批量已读" }).click();
    const target = page.locator(".notification-item").filter({ hasText: "有课程维护事项等待接手" });
    await target.getByRole("checkbox").check();
    await page.getByRole("button", { name: "标为已读（1）" }).click();
    await expect(target).toHaveCount(0);
    await page.getByRole("button", { name: "仅看未读" }).click();
    await expect(target).toHaveAttribute("data-read", "true");
    await expect(headerNotificationLink(page)).toContainText("4");
    expect(server.state.notificationReadCalls).toEqual([
      { notificationId: server.notificationIds.maintenanceFallback },
    ]);

    await page.route(/\/api\/v1\/notifications(?:\?.*)?$/u, (route) =>
      route.fulfill({
        status: 503,
        json: { code: "DEPENDENCY_UNAVAILABLE", message: "通知服务暂不可用。" },
      }),
    );
    await page.getByRole("button", { name: "刷新" }).click();
    await expect(page.getByRole("alert")).toContainText("通知服务暂不可用");
    await page.unroute(/\/api\/v1\/notifications(?:\?.*)?$/u);
    await page.getByRole("button", { name: "重试" }).click();
    await expect(page.locator(".notification-item")).toHaveCount(6);
  });
});

test.describe("管理端通知来源", () => {
  test("反馈深链与来源标读失败重试，保留原 transferId 与失效邀请", async ({ page }) => {
    const server = await openNotifications(page);
    const feedbackRow = page
      .locator(".notification-item")
      .filter({ hasText: "有一条资料内容反馈交由管理员处理" });
    await feedbackRow.getByRole("button", { name: "查看反馈详情" }).click();
    await expect(page).toHaveURL(new RegExp(`/feedback/${server.feedbackIds.assigned}$`));
    await expect(page.getByRole("heading", { name: "反馈详情", level: 2 })).toBeVisible();
    await page.reload();
    await expect(page).toHaveURL(new RegExp(`/feedback/${server.feedbackIds.assigned}$`));
    await expect(page.getByRole("heading", { name: "反馈详情", level: 2 })).toBeVisible();

    await page.goto("/notifications");
    await page.route(
      /\/api\/v1\/notifications\/[^/]+\/read$/u,
      (route) =>
        route.fulfill({
          status: 503,
          json: { code: "DEPENDENCY_UNAVAILABLE", message: "通知服务暂不可用。" },
        }),
      { times: 1 },
    );
    const transferRow = page
      .locator(".notification-item")
      .filter({ hasText: "收到课程维护事项移交请求" });
    await transferRow.getByRole("button", { name: "查看课程维护事项" }).click();
    await expect(page).toHaveURL(
      new RegExp(
        `/maintenance/${server.maintenanceIds.transfer}\\?transferId=${server.transferIds.original}$`,
      ),
    );
    await expect(page.getByText("原邀请已失效")).toBeVisible();
    await expect(page.getByRole("button", { name: "接受移交" })).toHaveCount(0);

    await page.getByRole("link", { name: "返回站内通知" }).click();
    await expect(page).toHaveURL(/\/notifications$/);
    const retryRow = page
      .locator(".notification-item")
      .filter({ hasText: "收到课程维护事项移交请求" });
    await expect(retryRow).toHaveAttribute("data-read", "false");
    await expect(page.getByRole("alert")).toContainText("标为已读服务暂不可用");
    await expect(headerNotificationLink(page)).toContainText("4");
    await page.getByRole("button", { name: "重试标读" }).click();
    await expect(retryRow).toHaveAttribute("data-read", "true");
    await expect(page.getByRole("alert")).toHaveCount(0);
    expect(server.state.notificationReadCalls).toHaveLength(2);
    expect(server.state.notificationReadCalls.at(-1)).toEqual({
      notificationId: server.notificationIds.maintenanceTransfer,
    });
    await expect(headerNotificationLink(page)).toContainText("3");

    await retryRow.getByRole("button", { name: "查看课程维护事项" }).click();
    await expect(page).toHaveURL(
      new RegExp(
        `/maintenance/${server.maintenanceIds.transfer}\\?transferId=${server.transferIds.original}$`,
      ),
    );
    await page.reload();
    await expect(page).toHaveURL(new RegExp(`transferId=${server.transferIds.original}`));
    await expect(page.getByText("原邀请已失效")).toBeVisible();
  });
});

test.describe("管理端课程维护兜底与处理", () => {
  test("管理员从兜底队列指派教师，并从共享池接手事项", async ({ page }) => {
    const server = await mockAdminApi(page);
    server.signInAs("ADMIN");
    await page.goto("/maintenance");
    await expect(page.getByRole("heading", { name: "课程维护待办", level: 2 })).toBeVisible();
    await expect(page.getByRole("tab", { name: "兜底队列" })).toHaveAttribute(
      "aria-selected",
      "true",
    );
    const fallbackRow = page
      .getByRole("table", { name: "课程维护待办列表" })
      .locator("tbody tr")
      .filter({ hasText: "示例课程 A" });
    await fallbackRow.getByRole("button", { name: "查看" }).click();
    await expect(page).toHaveURL(new RegExp(`/maintenance/${server.maintenanceIds.fallback}$`));

    await page.getByLabel("指派教师").selectOption(server.accountIds.teacher);
    await page.getByRole("button", { name: "指派教师" }).click();
    await expect(page.getByText("已指派教师处理该事项。")).toBeVisible();
    await expect(page.locator(".detail").first()).toContainText("示例教师");
    await expect(page.locator(".maintenance-history")).toContainText("管理员指派");
    const assign = server.state.maintenanceActionCalls.at(-1);
    expect(assign.body).toMatchObject({
      action: "ASSIGN_FALLBACK",
      expectedRevision: 3,
      targetAccountId: server.accountIds.teacher,
    });
    expect(assign.idempotencyKey).toBeTruthy();

    await page.goto("/maintenance");
    await page.getByRole("tab", { name: "共享池" }).click();
    const sharedRow = page
      .getByRole("table", { name: "课程维护待办列表" })
      .locator("tbody tr")
      .filter({ hasText: "示例课程 B" });
    await sharedRow.getByRole("button", { name: "查看" }).click();
    await page.getByRole("button", { name: "接手事项" }).click();
    await expect(page.getByText("已接手该事项。")).toBeVisible();
    await expect(page.locator(".detail").first()).toContainText("示例管理员");
    expect(server.state.maintenanceActionCalls.at(-1).body).toMatchObject({
      action: "CLAIM",
      expectedRevision: 2,
    });
  });

  test("移交深链使用原 transferId，较新的待确认请求才可接受", async ({ page }) => {
    const server = await mockAdminApi(page);
    server.signInAs("ADMIN");
    await page.goto(
      `/maintenance/${server.maintenanceIds.transfer}?transferId=${server.transferIds.original}`,
    );
    await expect(page.getByText("原邀请已失效")).toBeVisible();
    await expect(page.getByRole("button", { name: "接受移交" })).toHaveCount(0);
    await expect(page.getByRole("button", { name: "拒绝移交" })).toHaveCount(0);

    await page.goto(
      `/maintenance/${server.maintenanceIds.transfer}?transferId=${server.transferIds.newer}`,
    );
    await expect(page.getByRole("button", { name: "接受移交" })).toBeVisible();
    await page.getByRole("button", { name: "接受移交" }).click();
    await expect(page.getByText("已接受移交。")).toBeVisible();
    const call = server.state.maintenanceActionCalls.at(-1);
    expect(call.body).toMatchObject({
      action: "ACCEPT_TRANSFER",
      expectedRevision: 4,
      transferId: server.transferIds.newer,
    });
    await expect(page.locator(".maintenance-history")).toContainText("接受移交");
  });
});

test("切回窗口时同步新通知和未读数", async ({ page }) => {
  const server = await openNotifications(page);
  const cards = page.locator(".notification-item");
  await expect(cards).toHaveCount(6);
  await expect(headerNotificationLink(page)).toContainText("5");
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
  await expect(headerNotificationLink(page)).toContainText("6");
});
