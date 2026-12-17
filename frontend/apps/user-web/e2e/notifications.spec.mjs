import { mkdirSync } from "node:fs";
import { resolve } from "node:path";
import { expect, test } from "@playwright/test";
import { createAccountDouble } from "./support/fake-account-api.mjs";
import { USER_ACTIVITY_IDS, createUserActivityDouble } from "./support/fake-activity-api.mjs";

const shots = resolve("test-results", "screens");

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

async function capture(page, name, viewport, fullPage = true) {
  mkdirSync(shots, { recursive: true });
  await page.setViewportSize(viewport);
  await page.screenshot({
    path: resolve(shots, `${name}.png`),
    fullPage,
    animations: "disabled",
  });
}

test.describe("通知标读操作", () => {
  test("仅显示本人通知，支持未读筛选、分页、刷新与标为已读失败重试", async ({ page }) => {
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
    await expect(unknown.getByRole("button", { name: "标为已读" })).toBeVisible();

    await page.getByRole("button", { name: "仅看未读" }).click();
    await expect.poll(() => activity.state.notificationRequests.at(-1)?.unreadOnly).toBe("true");
    await expect(page.locator(".notification-item")).toHaveCount(4);
    await page.getByRole("button", { name: "仅看未读" }).click();
    await expect.poll(() => activity.state.notificationRequests.at(-1)?.unreadOnly).toBe("false");

    activity.fail("markRead", {
      status: 503,
      code: "DEPENDENCY_UNAVAILABLE",
      message: "标读服务暂不可用。",
      once: true,
    });
    const first = page.locator(".notification-item").first();
    await first.getByRole("button", { name: "标为已读" }).click();
    await expect(page.getByRole("alert")).toContainText("标为已读服务暂不可用");
    await expect(first).toHaveAttribute("data-read", "false");
    await page.getByRole("button", { name: "重试标读" }).click();
    await expect(first).toHaveAttribute("data-read", "true");
    await expectMenuUnreadCount(page, 3);
    await expect.poll(() => activity.state.notificationReadCalls.length).toBe(1);

    await page.getByRole("button", { name: "刷新" }).click();
    await expect
      .poll(() => activity.state.notificationRequests.at(-1))
      .toMatchObject({ page: "1" });
  });

  test("批量标读只处理勾选的通知，部分失败后可重试", async ({ page }) => {
    const { activity } = await setup(page);
    await page.goto("/notifications");
    await page.getByRole("button", { name: "仅看未读" }).click();
    const rows = page.locator(".notification-item");
    await expect(rows).toHaveCount(4);
    await expect(page.getByRole("checkbox")).toHaveCount(0);
    await page.getByRole("button", { name: "批量已读" }).click();
    await rows.nth(0).getByRole("checkbox").check();
    await rows.nth(1).getByRole("checkbox").check();
    activity.fail("markRead", {
      status: 503,
      code: "DEPENDENCY_UNAVAILABLE",
      message: "通知服务暂不可用。",
      once: true,
    });
    await page.getByRole("button", { name: "标为已读（2）" }).click();
    await expect(page.getByRole("alert")).toContainText("1 条通知标读失败");
    await expect(rows).toHaveCount(3);
    await expect(page.getByRole("checkbox", { checked: true })).toHaveCount(1);
    await page.getByRole("button", { name: "标为已读（1）" }).click();
    await expect(rows).toHaveCount(2);
    await expect(page.getByRole("checkbox")).toHaveCount(0);
    await expect.poll(() => activity.state.notificationReadCalls.length).toBe(2);
    await expectMenuUnreadCount(page, 2);
  });
});

test.describe("通知列表读取", () => {
  test("分页和显式刷新回到第一页", async ({ page }) => {
    const { activity } = await setup(page);
    activity.state.notifications = Array.from({ length: 25 }, (_, index) => ({
      notificationId: `33333333-3333-4333-8333-${String(index + 1).padStart(12, "0")}`,
      subjectType: "FEEDBACK",
      subjectId: USER_ACTIVITY_IDS.feedback,
      feedbackId: USER_ACTIVITY_IDS.feedback,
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
    await expect.poll(() => activity.state.notificationRequests.at(-1)?.page).toBe("2");
    await page.getByRole("button", { name: "刷新" }).click();
    await expect.poll(() => activity.state.notificationRequests.at(-1)?.page).toBe("1");
    await expect(page.getByText(/第 1 \/ 2 页，共 25 条/)).toBeVisible();
  });

  test("加载失败和未读数失败不显示为空列表或零未读", async ({ page }) => {
    const { activity } = await setup(page);
    activity.fail("notifications", {
      status: 503,
      code: "DEPENDENCY_UNAVAILABLE",
      message: "通知服务暂不可用。",
    });
    activity.fail("unreadCount", {
      status: 503,
      code: "DEPENDENCY_UNAVAILABLE",
      message: "通知服务暂不可用。",
    });
    await page.goto("/notifications");
    await expect(page.getByRole("alert")).toContainText("通知服务暂不可用");
    await expect(page.getByText("暂无通知。")).toHaveCount(0);
    await accountMenuTrigger(page).press("Enter");
    await expect(
      headerNotificationLink(page).locator(".notification-badge.is-error"),
    ).toHaveAttribute("title", "未读数暂不可用");
    await accountMenuTrigger(page).press("Escape");
    activity.clearFailure("notifications");
    activity.clearFailure("unreadCount");
    await page.getByRole("button", { name: "重试" }).click();
    await expect(page.locator(".notification-item")).toHaveCount(5);
    activity.state.notifications = [];
    await page.getByRole("button", { name: "刷新" }).click();
    await expect(page.getByText("暂无通知。")).toBeVisible();
    await expect(page.locator(".account-unread-dot")).toHaveCount(0);
    await expectMenuUnreadCount(page, 0);
  });
});

test("来源权限独立：失效来源显示统一提示且可返回通知中心", async ({ page }) => {
  const { activity } = await setup(page);
  const missingFeedbackId = "dddddddd-2222-4222-8222-000000000099";
  activity.state.notifications.unshift({
    notificationId: "11111111-2222-4222-8222-000000000099",
    subjectType: "FEEDBACK",
    subjectId: missingFeedbackId,
    feedbackId: missingFeedbackId,
    eventType: "FEEDBACK_REPLIED",
    summary: "你的反馈已回复",
    reason: "你的反馈已回复",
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
  test("来源打开后返回通知中心可重试标读", async ({ page }) => {
    const { activity } = await setup(page);
    activity.fail("markRead", {
      status: 503,
      code: "DEPENDENCY_UNAVAILABLE",
      message: "通知服务暂不可用。",
      once: true,
    });
    await page.goto("/notifications");
    await page
      .locator(".notification-item")
      .first()
      .getByRole("button", { name: "查看课程维护事项" })
      .click();
    await expect(page.getByText("原邀请已失效")).toBeVisible();
    await expectMenuUnreadCount(page, 4);
    await page.getByRole("link", { name: "返回站内通知" }).click();
    const item = page.locator(".notification-item").first();
    await expect(item).toHaveAttribute("data-read", "false");
    await expect(page.getByRole("alert")).toContainText("标为已读服务暂不可用");
    await capture(page, "notification-source-mark-error-user", { width: 1280, height: 800 });
    await page.getByRole("button", { name: "重试标读" }).click();
    await expect(item).toHaveAttribute("data-read", "true");
    await expect(page.getByRole("alert")).toHaveCount(0);
    await expect.poll(() => activity.state.notificationReadCalls.length).toBe(1);
    await expectMenuUnreadCount(page, 3);
  });

  test("移交来源保留原 transferId，原邀请失效时不操作新邀请", async ({ page }) => {
    const { activity } = await setup(page);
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
    await expect.poll(() => activity.state.notificationReadCalls.length).toBe(1);
    await expect.poll(() => activity.state.maintenanceActionCalls.length).toBe(0);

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
  test("未登录直达维护详情，登录后恢复原移交邀请", async ({ page }) => {
    const account = createAccountDouble();
    await account.attach(page);
    const activity = createUserActivityDouble({ accountState: account.state });
    await activity.attach(page);
    const href = `/teacher/maintenance/${USER_ACTIVITY_IDS.maintenance.transfer}?transferId=${USER_ACTIVITY_IDS.transfers.original}`;
    await page.goto(href);
    await expect(page).toHaveURL(/\/login\?/);
    expect(new URL(page.url()).searchParams.get("redirect")).toBe(href);
    await page.getByLabel("邮箱").fill("teacher@example.test");
    await page.getByLabel("密码").fill("mock-pass-1234");
    await page.getByRole("button", { name: "登录", exact: true }).click();
    await expect(page).toHaveURL(href);
    await expect(page.getByText("原邀请已失效")).toBeVisible();
  });

  test("反馈通知进入提交人可见详情，刷新后深链保持并可提出异议", async ({ page }) => {
    const { activity } = await setup(page, { email: "student@example.test" });
    await page.goto("/notifications");
    const feedbackRow = page
      .locator(".notification-item[data-read='false']")
      .filter({ hasText: "你的反馈已回复" });
    await feedbackRow.getByRole("button", { name: "查看反馈详情" }).click();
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
  });
});

test.describe("课程维护工作台", () => {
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

    await page.getByLabel("目标维护人").selectOption("00000000-0000-4000-8000-000000000006");
    await page.getByRole("button", { name: "发起移交" }).click();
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

  test("修订号冲突后刷新详情与历史，保留当前动作按钮", async ({ page }) => {
    const { activity } = await setup(page);
    await page.goto(`/teacher/maintenance/${USER_ACTIVITY_IDS.maintenance.shared}`);
    await expect(page.getByRole("button", { name: "接手事项" })).toBeVisible();
    const item = activity.state.maintenance[USER_ACTIVITY_IDS.maintenance.shared];
    item.revision = 9;
    item.updatedAt = "2026-12-07T03:00:00Z";
    await page.getByRole("button", { name: "接手事项" }).click();
    await expect(page.getByRole("alert")).toContainText("事项已更新，请刷新后重试。");
    await expect(page.locator(".detail").first()).toContainText("9");
  });

  test("不可见或失效维护事项显示统一提示并可返回通知中心", async ({ page }) => {
    await setup(page);
    await page.goto("/teacher/maintenance/aaaaaaaa-2222-4222-8222-000000000099");
    await expect(page.getByRole("alert")).toContainText("该事项已失效或你暂无访问权限");
    await expect(page.getByRole("link", { name: "返回站内通知" })).toBeVisible();
  });
});

test.describe("顶部导航窄屏回归", () => {
  const longDisplayName = "用于验证窄屏头部布局的超长教师昵称账号";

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
        lastNavigationItem: boxOf(navigationItems.at(-1)),
        accountMenu: box(".account-menu"),
        accountTrigger: box(".account-trigger"),
        navigationItemCount: navigationItems.length,
      };
    });
  }

  async function expectHeaderFits(page, width) {
    const layout = await headerLayout(page);
    expect(layout.viewport).toBe(width);
    expect(layout.documentOverflow).toBeLessThanOrEqual(1);
    expect(layout.headerOverflow).toBeLessThanOrEqual(1);
    for (const part of [layout.brand, layout.accountMenu, layout.accountTrigger]) {
      expect(part).not.toBeNull();
      expect(part.width).toBeGreaterThan(0);
      expect(part.left).toBeGreaterThanOrEqual(-1);
      expect(part.right).toBeLessThanOrEqual(width + 1);
    }
    if (layout.navigationVisible) {
      expect(layout.navigationItemCount).toBeGreaterThan(0);
      expect(layout.lastNavigationItem).not.toBeNull();
      expect(layout.navigationContentOverflow, JSON.stringify(layout)).toBeLessThanOrEqual(1);
      expect(layout.lastNavigationItem.right).toBeLessThanOrEqual(layout.accountMenu.left + 1);
    }
  }

  test("长昵称在 390–1280px 下保持导航、通知入口和账号菜单可点击", async ({ page }) => {
    await setup(page, { displayName: longDisplayName });

    for (const width of [390, 721, 900, 1000, 1001, 1101, 1201, 1280]) {
      await page.setViewportSize({ width, height: 900 });
      await page.goto("/notifications");
      await expect(page.getByRole("heading", { name: "站内通知", level: 1 })).toBeVisible();
      await expectHeaderFits(page, width);

      const desktopNavigation = page.getByRole("navigation", { name: "主导航" });
      if (width <= 1000) {
        await expect(desktopNavigation).toBeHidden();
        await page.getByRole("button", { name: "打开导航" }).click();
        const drawer = page.getByRole("dialog", { name: "导航" });
        await expect(drawer).toBeVisible();
        const lastItem = drawer.getByRole("link", { name: "教师工作区" });
        await expect(lastItem).toBeInViewport();
        await lastItem.click();
      } else {
        await expect(desktopNavigation).toBeVisible();
        const lastItem = desktopNavigation.getByRole("link", { name: "教师工作区" });
        await expect(lastItem).toBeInViewport();
        await lastItem.click();
      }
      await expect(page).toHaveURL(/\/teacher$/);
      await page.getByRole("link", { name: "维护待办" }).click();
      await expect(page).toHaveURL(/\/teacher\/maintenance$/);

      const accountTrigger = accountMenuTrigger(page);
      await expect(accountTrigger).toHaveAccessibleDescription("有未读站内通知");
      await expect(accountTrigger.locator(".account-unread-dot")).toBeVisible();
      await expect(headerNotificationLink(page)).toHaveCount(0);
      await accountTrigger.click();
      await expect(page.locator(".account-identity-name")).toHaveText(longDisplayName);
      await headerNotificationLink(page).click();
      await expect(page).toHaveURL(/\/notifications$/);

      await accountTrigger.press("Enter");
      await page.locator(".account-popover").getByRole("link", { name: "我的反馈" }).click();
      await expect(page).toHaveURL(/\/feedback$/);
      await expectHeaderFits(page, width);
    }
  });
});

test.describe("通知中心截图证据", () => {
  test("桌面与窄屏站内通知状态", async ({ page }) => {
    await setup(page);
    await page.goto("/notifications");
    await expect(page.locator(".notification-item")).toHaveCount(5);
    await capture(page, "notification-center-user-desktop", { width: 1280, height: 800 });
    await capture(page, "notification-center-user-mobile", { width: 390, height: 844 });
  });
});
