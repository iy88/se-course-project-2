import { expect, test } from "@playwright/test";
import { createAccountDouble } from "./support/fake-account-api.mjs";
import { createDiscoveryDouble } from "./support/fake-discovery-api.mjs";
import { signOut } from "./support/session.mjs";

test("a sign-out in one tab re-verifies and clears the other tab", async ({ context }) => {
  const first = await context.newPage();
  const second = await context.newPage();
  const account = createAccountDouble();
  await account.attach(first);
  await account.attach(second);
  account.signInAs("student@example.test");

  await first.goto("/dashboard");
  await second.goto("/account");
  await expect(first.getByRole("heading", { name: "学习空间", level: 1 })).toBeVisible();
  await expect(second.getByRole("main").getByText("示例学生")).toBeVisible();

  await signOut(second, "示例学生");

  await expect(first).toHaveURL(/\/login\?redirect=%2Fdashboard$/);
  await expect(first.getByRole("heading", { name: "登录", level: 1 })).toBeVisible();
  await expect(first.getByRole("main")).not.toContainText("示例学生");
});

for (const path of ["/account", "/account/"]) {
  test(`a failing cross-tab re-check on ${path} hides the old account and stays retryable`, async ({
    context,
  }) => {
    const first = await context.newPage();
    const second = await context.newPage();
    const account = createAccountDouble();
    await account.attach(first);
    await account.attach(second);
    account.signInAs("student@example.test");

    await first.goto(path);
    await expect(first.getByRole("main").getByText("示例学生")).toBeVisible();

    await second.goto("/");
    account.fail({
      session: {
        status: 503,
        code: "AUTHENTICATION_UNAVAILABLE",
        message: "身份服务暂不可用。",
        delayMs: 1000,
      },
    });
    await second.evaluate(() => {
      const channel = new BroadcastChannel("p2-identity");
      channel.postMessage({ type: "signed-in", issuedAt: new Date().toISOString() });
      channel.close();
    });

    // While the re-check is in flight the old account must already be off screen.
    await expect(first.getByRole("main").getByRole("status")).toContainText("正在确认登录状态…");
    await expect(first.getByRole("main")).not.toContainText("示例学生");

    const panel = first
      .locator("section.status-card")
      .filter({ has: first.getByRole("heading", { name: "无法确认登录状态" }) });
    await expect(panel).toBeVisible();
    await expect(first).toHaveURL(/\/account\/?$/);
    await expect(first.getByRole("main")).not.toContainText("示例学生");
    await expect(first.locator(".app-header")).not.toContainText("示例学生");
    await expect(first.locator(".app-header")).not.toContainText("无法确认登录状态");
    // Only the body explains the failure, so the page offers exactly one retry.
    await expect(first.getByRole("button", { name: "重试" })).toHaveCount(1);

    account.clearFailures();
    await panel.getByRole("button", { name: "重试" }).click();
    await expect(first.getByRole("heading", { name: "账号设置", level: 1 })).toBeVisible();
    await expect(first.getByRole("main").getByText("示例学生")).toBeVisible();
    await expect(first.locator(".app-header")).toContainText("示例学生");
  });
}

test("a mobile public 503 is retryable in the body while navigation stays usable", async ({
  page,
}) => {
  await page.setViewportSize({ width: 390, height: 844 });
  const account = createAccountDouble();
  account.fail({
    session: { status: 503, code: "AUTHENTICATION_UNAVAILABLE", message: "身份服务暂不可用。" },
  });
  await account.attach(page);
  await createDiscoveryDouble().attach(page);

  await page.goto("/");
  const header = page.locator(".app-header");
  const main = page.getByRole("main");
  await expect(header).not.toContainText("暂时无法确认登录状态");
  await expect(header.getByRole("button", { name: "重试" })).toHaveCount(0);
  await expect(main.getByRole("alert")).toContainText("暂时无法确认登录状态");
  await expect(header.getByRole("alert")).toHaveCount(0);
  await expect(page.getByRole("button", { name: "重试" })).toHaveCount(1);
  await header.getByRole("button", { name: "打开导航" }).click();
  const menu = page.getByRole("dialog", { name: "导航" });
  await expect(menu).toBeVisible();
  await expect(menu.getByRole("alert")).toHaveCount(0);
  await menu.getByRole("button", { name: "关闭导航" }).click();
  await expect(main.getByRole("button", { name: "重试" })).toBeVisible();
  await expect(main.getByRole("link", { name: "浏览课程" })).toBeVisible();

  account.clearFailures();
  await main.getByRole("button", { name: "重试" }).click();
  await expect(page.getByRole("alert")).toHaveCount(0);
  await expect(header.getByRole("link", { name: "登录" })).toBeVisible();
});

test("a late sign-out broadcast does not clear a newer identity", async ({ page }) => {
  const account = createAccountDouble();
  await account.attach(page);

  await page.goto("/login");
  await page.getByLabel("邮箱").fill("student@example.test");
  await page.getByLabel("密码").fill("mock-pass-1234");
  await page.getByRole("button", { name: "登录", exact: true }).click();
  await expect(page.getByRole("heading", { name: "学习空间" })).toBeVisible();
  const firstIssuedAt = account.state.issuedAt;

  await signOut(page, "示例学生");
  await expect(page.getByRole("heading", { name: "选一门课，开始学", level: 1 })).toBeVisible();

  await page.goto("/login");
  await page.getByLabel("邮箱").fill("student@example.test");
  await page.getByLabel("密码").fill("mock-pass-1234");
  await page.getByRole("button", { name: "登录", exact: true }).click();
  await expect(page.getByRole("heading", { name: "学习空间" })).toBeVisible();

  await page.evaluate((issuedAt) => {
    const channel = new BroadcastChannel("p2-identity");
    channel.postMessage({ type: "signed-out", issuedAt });
    channel.close();
  }, firstIssuedAt);

  await page.waitForTimeout(600);
  await expect(page).toHaveURL(/\/dashboard$/);
  await expect(page.getByRole("heading", { name: "学习空间" })).toBeVisible();
  await expect(page.getByRole("button", { name: "账号菜单：示例学生" })).toBeVisible();
});
