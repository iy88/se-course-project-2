import { mkdirSync } from "node:fs";
import { resolve } from "node:path";
import { expect, test } from "@playwright/test";
import { mockAdminApi } from "./support/admin-api.mjs";

const shots = resolve("test-results", "screens");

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

async function capture(page, name, viewport) {
  mkdirSync(shots, { recursive: true });
  await page.setViewportSize(viewport);
  await page.screenshot({
    path: resolve(shots, `${name}.png`),
    fullPage: true,
    animations: "disabled",
  });
}

test.describe("管理端站内通知", () => {
  test("本人通知列表、仅未读、标记已读与未读数刷新", async ({ page }) => {
    const server = await openNotifications(page);
    await expect(page.locator(".notification-item")).toHaveCount(5);
    await expect(headerNotificationLink(page)).toContainText("4");
    await expect(page.locator(".notification-item").first()).toContainText(
      "收到课程维护事项移交请求",
    );
    await expect(page.locator(".notification-item").first()).toContainText("课程维护事项");

    await page.getByRole("button", { name: "仅看未读" }).click();
    await expect.poll(() => server.state.notificationRequests.at(-1)?.unreadOnly).toBe("true");
    await expect(page.locator(".notification-item")).toHaveCount(4);
    await page.getByRole("button", { name: "仅看未读" }).click();
    await expect.poll(() => server.state.notificationRequests.at(-1)?.unreadOnly).toBe("false");

    const target = page.locator(".notification-item").filter({ hasText: "有课程维护事项等待接手" });
    await target.getByRole("button", { name: "标为已读" }).click();
    await expect(target).toHaveAttribute("data-read", "true");
    await expect(headerNotificationLink(page)).toContainText("3");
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
    await expect(page.locator(".notification-item")).toHaveCount(5);
  });

  test("分页、显式刷新回第一页和空态", async ({ page }) => {
    const server = await mockAdminApi(page);
    server.signInAs("ADMIN");
    server.state.notifications = Array.from({ length: 25 }, (_, index) => ({
      notificationId: `33333333-aaaa-4333-8333-${String(index + 1).padStart(12, "0")}`,
      subjectType: "FEEDBACK",
      subjectId: server.feedbackIds.assigned,
      feedbackId: server.feedbackIds.assigned,
      eventType: "FEEDBACK_REPLIED",
      summary: `示例通知 ${index + 1}`,
      reason: `示例通知 ${index + 1}`,
      createdAt: `2026-12-04T${String(20 - (index % 10)).padStart(2, "0")}:00:00+08:00`,
      readAt: index % 2 === 0 ? "2026-12-04T21:12:00+08:00" : null,
    }));
    await page.goto("/notifications");
    await expect(page.locator(".notification-item")).toHaveCount(20);
    await expect(page.getByText(/第 1 \/ 2 页，共 25 条/)).toBeVisible();
    await page.getByRole("button", { name: "下一页" }).click();
    await expect(page.locator(".notification-item")).toHaveCount(5);
    await expect.poll(() => server.state.notificationRequests.at(-1)?.page).toBe("2");
    await page.getByRole("button", { name: "刷新" }).click();
    await expect.poll(() => server.state.notificationRequests.at(-1)?.page).toBe("1");
    await expect(page.getByText(/第 1 \/ 2 页，共 25 条/)).toBeVisible();

    server.state.notifications = [];
    await page.getByRole("button", { name: "刷新" }).click();
    await expect(page.getByText("暂无通知。")).toBeVisible();
  });
});

test.describe("管理端通知来源", () => {
  test("反馈与维护来源在管理端进入可刷新深链", async ({ page }) => {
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
    await page.reload();
    await expect(page).toHaveURL(new RegExp(`transferId=${server.transferIds.original}`));
    await expect(page.getByText("原邀请已失效")).toBeVisible();
  });

  test("来源打开后返回通知中心可重试标读", async ({ page }) => {
    await openNotifications(page);
    await page.route(
      /\/api\/v1\/notifications\/[^/]+\/read$/u,
      (route) =>
        route.fulfill({
          status: 503,
          json: { code: "DEPENDENCY_UNAVAILABLE", message: "通知服务暂不可用。" },
        }),
      { times: 1 },
    );
    const row = page.locator(".notification-item").first();
    await row.getByRole("button", { name: "查看课程维护事项" }).click();
    await expect(page.getByText("原邀请已失效")).toBeVisible();
    await page.getByRole("link", { name: "返回站内通知" }).click();
    await expect(row).toHaveAttribute("data-read", "false");
    await expect(page.getByRole("alert")).toContainText("标为已读服务暂不可用");
    await capture(page, "notification-source-mark-error-admin", { width: 1280, height: 800 });
    await page.getByRole("button", { name: "重试标读" }).click();
    await expect(row).toHaveAttribute("data-read", "true");
    await expect(page.getByRole("alert")).toHaveCount(0);
    await expect(headerNotificationLink(page)).toContainText("3");
  });

  test("来源失权或不存在时显示统一不可访问提示", async ({ page }) => {
    const server = await openNotifications(page);
    server.removeFeedback(server.feedbackIds.assigned);
    await page.goto(`/feedback/${server.feedbackIds.assigned}`);
    await expect(page.getByText("该事项已失效或你暂无访问权限")).toBeVisible();
    await expect(page.getByRole("link", { name: "返回站内通知" })).toBeVisible();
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

  test("管理端反馈详情提供受理入口并刷新阶段", async ({ page }) => {
    const server = await mockAdminApi(page);
    server.signInAs("ADMIN");
    const entry = server.state.feedback.find(
      (item) => item.feedbackId === server.feedbackIds.assigned,
    );
    entry.assignee = {
      id: server.accountIds.admin,
      name: "示例管理员",
      role: "ADMIN",
    };
    await page.goto(`/feedback/${server.feedbackIds.assigned}`);
    await expect(page.getByRole("heading", { name: "反馈详情", level: 2 })).toBeVisible();
    await page.getByRole("button", { name: "受理反馈" }).click();
    await expect(page.getByText("已受理反馈。")).toBeVisible();
    await expect(page.locator(".detail").first()).toContainText("处理中");
    await expect(page.getByRole("button", { name: "受理反馈" })).toHaveCount(0);
  });
});

test.describe("管理端通知截图证据", () => {
  test("桌面与窄屏站内通知状态", async ({ page }) => {
    const server = await mockAdminApi(page);
    server.signInAs("ADMIN");
    await page.goto("/notifications");
    await expect(page.locator(".notification-item")).toHaveCount(5);
    await capture(page, "notification-center-admin-desktop", { width: 1280, height: 800 });
    await capture(page, "notification-center-admin-mobile", { width: 390, height: 844 });
    await expect(headerNotificationLink(page)).toBeVisible();
  });
});

test.describe("管理端顶部导航窄屏回归", () => {
  const longDisplayName = "用于验证窄屏头部布局的超长管理员昵称账号";

  async function headerLayout(page) {
    return page.evaluate(() => {
      const boxOf = (element) => {
        if (!element) return null;
        const rect = element.getBoundingClientRect();
        return {
          left: rect.left,
          right: rect.right,
          width: rect.width,
          height: rect.height,
        };
      };
      const box = (selector) => boxOf(document.querySelector(selector));
      const header = document.querySelector(".app-header-inner");
      const navigation = document.querySelector(".site-navigation");
      const navigationItems = [
        ...document.querySelectorAll(".site-navigation > .site-navigation-link"),
      ];
      return {
        viewport: window.innerWidth,
        documentOverflow:
          document.documentElement.scrollWidth - document.documentElement.clientWidth,
        headerOverflow: header ? header.scrollWidth - header.clientWidth : 0,
        navigationVisible: navigation !== null && getComputedStyle(navigation).display !== "none",
        navigationContentOverflow: navigation ? navigation.scrollWidth - navigation.clientWidth : 0,
        brand: box(".site-brand"),
        identity: box(".app-identity"),
        lastNavigationItem: boxOf(navigationItems.at(-1)),
        notification: box(".notification-entry"),
        accountMenu: box(".account-menu"),
        accountTrigger: box(".account-trigger"),
      };
    });
  }

  async function expectHeaderFits(page, width) {
    const layout = await headerLayout(page);
    expect(layout.viewport).toBe(width);
    expect(layout.documentOverflow).toBeLessThanOrEqual(1);
    expect(layout.headerOverflow).toBeLessThanOrEqual(1);
    for (const part of [
      layout.brand,
      layout.identity,
      layout.notification,
      layout.accountMenu,
      layout.accountTrigger,
    ]) {
      expect(part).not.toBeNull();
      expect(part.width).toBeGreaterThan(0);
      expect(part.left).toBeGreaterThanOrEqual(-1);
      expect(part.right).toBeLessThanOrEqual(width + 1);
    }
    expect(layout.notification.right).toBeLessThanOrEqual(layout.accountMenu.left + 1);
    if (layout.navigationVisible) {
      expect(layout.lastNavigationItem).not.toBeNull();
      expect(layout.navigationContentOverflow, JSON.stringify(layout)).toBeLessThanOrEqual(1);
      expect(layout.lastNavigationItem.right).toBeLessThanOrEqual(layout.notification.left + 1);
    }
  }

  test("长昵称在 721–1280px 下保持导航、通知入口和账号菜单可点击", async ({ page }) => {
    const server = await mockAdminApi(page);
    const administrator = server.signInAs("ADMIN");
    administrator.displayName = longDisplayName;

    for (const width of [721, 900, 1000, 1001, 1101, 1201, 1280]) {
      await page.setViewportSize({ width, height: 900 });
      await page.goto("/notifications");
      await expect(page.getByRole("heading", { name: "站内通知", level: 1 })).toBeVisible();
      await expectHeaderFits(page, width);

      const desktopNavigation = page.getByRole("navigation", { name: "管理功能" });
      if (width <= 1000) {
        await expect(desktopNavigation).toBeHidden();
        await page.getByRole("button", { name: "打开导航" }).click();
        const drawer = page.getByRole("dialog", { name: "导航" });
        await expect(drawer).toBeVisible();
        const lastItem = drawer.getByRole("link", { name: "统计" });
        await expect(lastItem).toBeInViewport();
        await lastItem.click();
      } else {
        await expect(desktopNavigation).toBeVisible();
        const lastItem = desktopNavigation.getByRole("link", { name: "统计" });
        await expect(lastItem).toBeInViewport();
        await lastItem.click();
      }
      await expect(page).toHaveURL(/\/statistics$/);

      const notification = headerNotificationLink(page);
      await expect(notification).toBeVisible();
      await notification.click();
      await expect(page).toHaveURL(/\/notifications$/);

      const accountTrigger = page.getByRole("button", {
        name: `账号菜单：${longDisplayName}`,
      });
      await expect(accountTrigger).toBeVisible();
      await accountTrigger.click();
      await expect(page.locator(".account-popover")).toBeVisible();
      await expect(page.locator(".account-identity-name")).toHaveText(longDisplayName);
      await expectHeaderFits(page, width);
    }
  });
});
