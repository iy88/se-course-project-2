import { expect, test } from "@playwright/test";
import { mockAdminApi } from "./support/admin-api.mjs";
import { expectAccountList, signIn } from "./support/flow.mjs";

async function signOut(page) {
  await page.getByRole("button", { name: /账号菜单/ }).click();
  await page.getByRole("button", { name: "退出登录" }).click();
}

test.describe("退出与会话同步", () => {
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
});
