import { expect, test } from "@playwright/test";
import { mockAdminApi } from "./support/admin-api.mjs";
import { expectAccountList, signIn } from "./support/flow.mjs";

async function signOut(page) {
  await page.getByRole("button", { name: /账号菜单/ }).click();
  await page.getByRole("button", { name: "退出登录" }).click();
}

test.describe("退出与会话同步", () => {
  test("账号菜单进入与业务端共用的账号设置页面", async ({ page }) => {
    await mockAdminApi(page);
    await signIn(page);
    await expectAccountList(page);
    await page.getByRole("button", { name: /账号菜单/ }).click();
    await page.getByRole("link", { name: "账号设置" }).click();
    await expect(page).toHaveURL(/\/account$/);
    await expect(page.getByRole("heading", { name: "账号设置" })).toBeVisible();
    await expect(page.getByRole("heading", { name: "账号资料" })).toBeVisible();
    await expect(page.getByRole("heading", { name: "修改密码" })).toBeVisible();
    await expect(page.getByRole("heading", { name: "更换邮箱" })).toBeVisible();
  });

  test("退出后刷新与返回都不能再看到管理内容", async ({ page }) => {
    await mockAdminApi(page);
    await signIn(page);
    await expectAccountList(page);
    await signOut(page);
    await expect(page.getByRole("heading", { name: "管理员登录" })).toBeVisible();

    await page.reload();
    await expect(page.getByRole("heading", { name: "管理员登录" })).toBeVisible();

    await page.goBack();
    await expect(page.getByRole("heading", { name: "管理员登录" })).toBeVisible();
    await expect(page.locator("table.table")).toHaveCount(0);
  });

  test("退出未确认时保留身份并提示重试", async ({ page }) => {
    const server = await mockAdminApi(page);
    await signIn(page);
    await expectAccountList(page);
    server.failOnce("signOut", {
      status: 503,
      code: "DEPENDENCY_UNAVAILABLE",
      message: "注销未确认。",
    });
    await signOut(page);
    await expect(page.getByText("当前操作暂不可用，请稍后重试。")).toBeVisible();
    await expect(page.getByRole("navigation", { name: "管理功能" })).toBeVisible();
  });

  test("同端两个标签：一处注销，另一处重新核验并清理", async ({ browser, baseURL }) => {
    const context = await browser.newContext({ baseURL });
    await mockAdminApi(context);
    const first = await context.newPage();
    await signIn(first);
    await expectAccountList(first);

    const second = await context.newPage();
    await second.goto("/accounts");
    await expectAccountList(second);

    await signOut(first);
    await expect(second.getByRole("heading", { name: "管理员登录" })).toBeVisible();
    await expect(second.locator("table.table")).toHaveCount(0);
    await context.close();
  });

  test("迟到的注销广播不清掉重新登录后的身份", async ({ browser, baseURL }) => {
    const context = await browser.newContext({ baseURL });
    const server = await mockAdminApi(context);
    const first = await context.newPage();
    await signIn(first);
    await expectAccountList(first);
    const earlierIssuedAt = server.currentIssuedAt();

    // The earlier session ends without announcing it, then this tab signs in again.
    server.signedOutOnServer();
    const second = await context.newPage();
    await signIn(second);
    await expectAccountList(second);

    // A sign-out announcement for the earlier session arrives after the new one was established.
    await second.evaluate((issuedAt) => {
      const channel = new BroadcastChannel("p2-identity");
      channel.postMessage({ type: "signed-out", issuedAt });
      channel.close();
    }, earlierIssuedAt);
    await second.waitForTimeout(400);

    await expectAccountList(second);
    await expect(second.getByRole("navigation", { name: "管理功能" })).toBeVisible();
    await context.close();
  });
});
