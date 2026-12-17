import { expect, test } from "@playwright/test";
import { mockAdminApi } from "./support/admin-api.mjs";
import { expectAccountList, signIn } from "./support/flow.mjs";

test.describe("登录后恢复原管理深链", () => {
  test("匿名打开账号详情，登录后回到同一账号", async ({ page }) => {
    const server = await mockAdminApi(page);
    await page.goto(`/accounts/${server.accountIds.student}`);
    await expect(page.getByRole("heading", { name: "管理员登录" })).toBeVisible();

    await signIn(page, { navigate: false });

    await expect(page.getByRole("heading", { name: "账号详情" })).toBeVisible();
    await expect(page.getByText("student@example.test")).toBeVisible();
    await expect(page).toHaveURL(new RegExp(`/accounts/${server.accountIds.student}$`));
  });

  test("指向外部站点的回跳参数被丢弃，回到账号列表", async ({ page }) => {
    await mockAdminApi(page);
    await page.goto("/sign-in?redirect=https%3A%2F%2Fevil.example%2Fpwned");
    await signIn(page, { navigate: false });

    await expectAccountList(page);
    await expect(page).toHaveURL(/\/accounts(\?|$)/);
  });
});
