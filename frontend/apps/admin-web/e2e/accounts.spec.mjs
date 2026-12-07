import { expect, test } from "@playwright/test";
import { mockAdminApi } from "./support/admin-api.mjs";
import { expectAccountList } from "./support/flow.mjs";

test.describe("账号列表与启停", () => {
  test("列表显示稳定分页与总数", async ({ page }) => {
    const server = await mockAdminApi(page);
    server.signInAs("ADMIN");
    await page.goto("/accounts");
    await expectAccountList(page);
    await expect(page.getByText(/共 25 条/)).toBeVisible();
    await expect(page.locator("tbody tr")).toHaveCount(20);
  });

  test("按账号状态筛选后只显示该状态", async ({ page }) => {
    const server = await mockAdminApi(page);
    server.signInAs("ADMIN");
    await page.goto("/accounts");
    await page.getByLabel("账号状态").selectOption("DISABLED");
    await page.getByRole("button", { name: "查询" }).click();
    await expect(page.locator("tbody tr")).toHaveCount(1);
    await expect(page.locator("tbody tr")).toContainText("disabled@example.test");
    await expect(page).toHaveURL(/accountStatus=DISABLED/);
  });

  test("翻到第二页", async ({ page }) => {
    const server = await mockAdminApi(page);
    server.signInAs("ADMIN");
    await page.goto("/accounts");
    await page.getByRole("button", { name: "下一页" }).click();
    await expect(page.locator("tbody tr")).toHaveCount(5);
    await expect(page).toHaveURL(/page=2/);
  });

  test("详情展示字段并可停用账号", async ({ page }) => {
    const server = await mockAdminApi(page);
    server.signInAs("ADMIN");
    await page.goto(`/accounts/${server.accountIds.student}`);
    await expect(page.getByRole("heading", { name: "账号详情" })).toBeVisible();
    await expect(page.getByText("student@example.test")).toBeVisible();
    await page.getByRole("button", { name: "停用账号" }).click();
    await expect(page.getByText("已停用该账号。")).toBeVisible();
    await expect(page.locator(".detail-row").filter({ hasText: "账号状态" })).toContainText(
      "DISABLED",
    );
  });

  test("过期修订号提示刷新后重试", async ({ page }) => {
    const server = await mockAdminApi(page);
    server.signInAs("ADMIN");
    await page.goto(`/accounts/${server.accountIds.student}`);
    await expect(page.locator(".detail-row").filter({ hasText: "修订号" })).toContainText("1");
    server.bumpAccountRevision(server.accountIds.student);
    await page.getByRole("button", { name: "停用账号" }).click();
    await expect(page.getByText("数据已被其他操作更新，请刷新后重试。")).toBeVisible();
    await page.getByRole("button", { name: "刷新详情" }).click();
    await page.getByRole("button", { name: "停用账号" }).click();
    await expect(page.getByText("已停用该账号。")).toBeVisible();
  });

  test("管理员目标不能被停用", async ({ page }) => {
    const server = await mockAdminApi(page);
    server.signInAs("ADMIN");
    await page.goto(`/accounts/${server.accountIds.admin}`);
    await page.getByRole("button", { name: "停用账号" }).click();
    await expect(page.getByText("管理员账号不能被停用。")).toBeVisible();
    await expect(page.locator(".detail-row").filter({ hasText: "账号状态" })).toContainText(
      "ENABLED",
    );
  });
});
