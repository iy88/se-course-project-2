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

  test("匿名打开申请详情，登录后回到同一申请", async ({ page }) => {
    const server = await mockAdminApi(page);
    await page.goto(`/teacher-applications/${server.accountIds.pendingApplication}`);
    await expect(page.getByRole("heading", { name: "管理员登录" })).toBeVisible();

    await signIn(page, { navigate: false });

    await expect(page.getByRole("heading", { name: "申请详情" })).toBeVisible();
    await expect(page.getByText("承担本学期的教学工作")).toBeVisible();
    await expect(page).toHaveURL(
      new RegExp(`/teacher-applications/${server.accountIds.pendingApplication}$`),
    );
  });

  test("匿名打开带筛选的账号列表，登录后保留筛选", async ({ page }) => {
    await mockAdminApi(page);
    await page.goto("/accounts?accountStatus=DISABLED&page=1&size=20&sort=createdAt,desc");
    await expect(page.getByRole("heading", { name: "管理员登录" })).toBeVisible();

    await signIn(page, { navigate: false });

    await expectAccountList(page);
    await expect(page.locator("tbody tr")).toHaveCount(1);
    await expect(page.locator("tbody tr")).toContainText("disabled@example.test");
    await expect(page).toHaveURL(/accountStatus=DISABLED/);
  });

  test("指向外部站点的回跳参数被丢弃，回到账号列表", async ({ page }) => {
    await mockAdminApi(page);
    await page.goto("/sign-in?redirect=https%3A%2F%2Fevil.example%2Fpwned");
    await signIn(page, { navigate: false });

    await expectAccountList(page);
    await expect(page).toHaveURL(/\/accounts(\?|$)/);
  });

  test("未知管理路由回退到账号列表", async ({ page }) => {
    await mockAdminApi(page);
    await page.goto("/sign-in?redirect=%2Fnot-a-route");
    await signIn(page, { navigate: false });

    await expectAccountList(page);
  });

  test("已登录管理员打开登录页时直接进入请求的管理对象", async ({ page }) => {
    const server = await mockAdminApi(page);
    server.signInAs("ADMIN");
    await page.goto(`/sign-in?redirect=%2Faccounts%2F${server.accountIds.teacher}`);
    await expect(page.getByRole("heading", { name: "账号详情" })).toBeVisible();
    await expect(page).toHaveURL(new RegExp(`/accounts/${server.accountIds.teacher}$`));
  });
});
