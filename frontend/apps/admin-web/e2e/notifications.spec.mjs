import {
  expectMenuUnreadCount,
  openNotificationsFromMenu,
} from "../../../e2e/support/notification-menu.mjs";
import { expect, test } from "@playwright/test";
import { mockAdminApi } from "./support/admin-api.mjs";

async function openNotifications(page) {
  const server = await mockAdminApi(page);
  server.signInAs("ADMIN");
  await page.goto("/notifications");
  await expect(page.getByRole("heading", { name: "站内通知", level: 1 })).toBeVisible();
  return server;
}

test.describe("管理端站内通知", () => {
  test("窄屏从账号菜单进入通知，读完最后一条后头像红点和计数消失", async ({ page }) => {
    await page.setViewportSize({ width: 375, height: 812 });
    const server = await mockAdminApi(page);
    server.signInAs("ADMIN");
    server.state.notifications = server.state.notifications.filter(
      (item) => item.notificationId === server.notificationIds.unknown,
    );
    await page.goto("/accounts");
    const trigger = page.getByRole("button", { name: /^账号菜单/ });
    await expect(trigger).toHaveAccessibleDescription("有未读站内通知");
    await expect(trigger.locator(".account-unread-dot")).toBeVisible();
    await expect(page.getByRole("link", { name: /站内通知/ })).toHaveCount(0);
    await trigger.click();
    const links = page.locator(".account-popover").getByRole("link");
    await expect(links.first()).toHaveAccessibleName("站内通知 未读 1 条");
    await links.first().click();
    await expect(page).toHaveURL(/\/notifications$/);
    await expect(trigger).toHaveAttribute("aria-expanded", "false");
    await page.getByRole("button", { name: "标为已读：未来通知类型" }).click();
    await expectMenuUnreadCount(page, 0);
    await expect(trigger).toHaveAccessibleDescription("");
  });

  test("本人通知列表、仅未读、批量标记已读与未读数刷新", async ({ page }) => {
    const server = await openNotifications(page);
    await expect(page.locator(".notification-item")).toHaveCount(6);
    await expectMenuUnreadCount(page, 5);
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
    await expectMenuUnreadCount(page, 4);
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

    await openNotificationsFromMenu(page, 4);
    await expect(feedbackRow).toHaveAttribute("data-read", "true");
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
    await expectMenuUnreadCount(page, 4);
    await page.getByRole("button", { name: "重试标读" }).click();
    await expect(retryRow).toHaveAttribute("data-read", "true");
    await expect(page.getByRole("alert")).toHaveCount(0);
    expect(server.state.notificationReadCalls).toHaveLength(2);
    expect(server.state.notificationReadCalls.at(-1)).toEqual({
      notificationId: server.notificationIds.maintenanceTransfer,
    });
    await expectMenuUnreadCount(page, 3);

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

test("账号目录只发送符合长度规则的搜索词", async ({ page }) => {
  const server = await mockAdminApi(page);
  server.signInAs("ADMIN");
  const requests = [];
  page.on("request", (req) => {
    const url = new URL(req.url());
    if (url.pathname.endsWith("/admin/accounts")) requests.push(url.searchParams.get("query"));
  });
  await page.goto(`/maintenance/${server.maintenanceIds.fallback}`);
  const choices = page.getByLabel("指派教师");
  await choices.selectOption(server.accountIds.teacher);
  const search = page.getByLabel("按邮箱或昵称搜索");
  for (const text of [" 李 ", "a", "𠮷", "a".repeat(255)]) {
    await search.fill(text);
    await expect(
      page.getByRole("status").filter({ hasText: /至少输入|搜索内容过长/ }),
    ).toBeVisible();
    await expect(page.getByRole("button", { name: "指派教师" })).toBeDisabled();
    await page.waitForTimeout(300);
  }
  expect(requests).toEqual([null]);
  for (const text of ["𠮷田", "a".repeat(254)]) {
    await search.fill(text);
    await expect(choices).toContainText("没有匹配的账号");
    expect(requests.at(-1)).toBe(text);
  }
  await search.clear();
  await expect(choices).toHaveValue("");
  await expect(choices).toBeEnabled();
});

test("兜底指派区分加载失败、暂无教师和邮箱无匹配，重试保留搜索词", async ({ page }) => {
  const server = await mockAdminApi(page);
  server.signInAs("ADMIN");
  const teacher = server.state.accounts.find(
    (account) => account.accountId === server.accountIds.teacher,
  );
  teacher.accountStatus = "DISABLED";
  await page.goto(`/maintenance/${server.maintenanceIds.fallback}`);
  const choices = page.getByLabel("指派教师");
  await expect(choices).toContainText("暂无可选账号");
  await expect(choices).toBeDisabled();
  teacher.accountStatus = "ENABLED";
  const search = page.getByLabel("按邮箱或昵称搜索");
  await search.fill("missing@example.test");
  await expect(choices).toContainText("没有匹配的账号");
  await page.route("**/admin/accounts?*", (route) =>
    route.fulfill({ status: 503, json: { code: "DEPENDENCY_UNAVAILABLE" } }),
  );
  await search.fill(teacher.email);
  await expect(page.getByText("查询账号失败。")).toBeVisible();
  await expect(page.getByRole("button", { name: "指派教师" })).toBeDisabled();
  await page.unroute("**/admin/accounts?*");
  await page.getByRole("button", { name: "重试" }).click();
  await expect(choices).toContainText(teacher.email);
  await expect(search).toHaveValue(teacher.email);
  await expect(choices).toHaveValue("");
});

test("兜底指派翻页清空旧选择，邮箱检索回到首页并找到第 101 名教师", async ({ page }) => {
  const server = await mockAdminApi(page);
  server.signInAs("ADMIN");
  const teacher = server.state.accounts.find(
    (account) => account.accountId === server.accountIds.teacher,
  );
  for (let i = 1; i <= 100; i++) {
    server.state.accounts.push({
      ...teacher,
      accountId: `77777777-7777-4777-8777-${String(i).padStart(12, "0")}`,
      email: `teacher${i}@example.test`,
    });
  }
  await page.goto(`/maintenance/${server.maintenanceIds.fallback}`);
  const form = page.locator("form").filter({ has: page.getByLabel("指派教师") });
  const choices = page.getByLabel("指派教师");
  const submit = page.getByRole("button", { name: "指派教师" });
  const previous = form.getByRole("button", { name: "上一页" });
  const next = form.getByRole("button", { name: "下一页" });
  await expect(previous).toBeDisabled();
  await expect(choices).not.toContainText("teacher100@example.test");
  await choices.selectOption(server.accountIds.teacher);
  await expect(submit).toBeEnabled();
  await next.click();
  await expect(form).toContainText("第 2 页，共 101 个账号");
  await expect(choices).toHaveValue("");
  await expect(submit).toBeDisabled();
  await previous.click();
  await expect(form).toContainText("第 1 页，共 101 个账号");
  for (let pageNo = 2; pageNo <= 6; pageNo++) {
    await next.click();
    await expect(form).toContainText(`第 ${pageNo} 页，共 101 个账号`);
  }
  await expect(next).toBeDisabled();
  await expect(choices).toContainText("teacher100@example.test");
  await page.getByLabel("按邮箱或昵称搜索").fill("teacher100@example.test");
  await expect(choices.locator("option")).toHaveCount(2);
  await expect(next).toHaveCount(0);
  await choices.selectOption({ label: "示例教师（teacher100@example.test）" });
  await submit.click();
  await expect(page.getByText("已指派教师处理该事项。")).toBeVisible();
  expect(server.state.maintenanceActionCalls.at(-1).body.targetAccountId).toBe(
    "77777777-7777-4777-8777-000000000100",
  );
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

    const search = page.getByLabel("按邮箱或昵称搜索");
    const results = page.getByLabel("指派教师");
    await results.selectOption(server.accountIds.teacher);
    const query = page.waitForRequest(
      (req) => new URL(req.url()).searchParams.get("query") === "teacher@example.test",
    );
    await search.fill("teacher@example.test");
    await expect(page.getByRole("button", { name: "指派教师" })).toBeDisabled();
    const params = new URL((await query).url()).searchParams;
    expect(params.get("role")).toBe("TEACHER");
    expect(params.get("teacherQualificationStatus")).toBe("APPROVED");
    expect(params.get("accountStatus")).toBe("ENABLED");
    await results.selectOption({ label: "示例教师（teacher@example.test）" });
    await expect(results).not.toContainText(server.accountIds.teacher);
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
  await expectMenuUnreadCount(page, 5);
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
  await expectMenuUnreadCount(page, 6);
});
