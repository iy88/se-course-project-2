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
    await expect(page.locator(".pagination .page-size")).toBeVisible();
    await expect(page.getByLabel("排序")).toHaveCount(0);
    await expect(page.getByRole("button", { name: "刷新" })).toBeVisible();
    await expect(page.getByRole("link", { name: "邀请教师" })).toHaveCount(0);
    await expect(page.getByRole("columnheader", { name: /创建时间/ })).toBeVisible();
    expect(
      await page
        .locator("thead th")
        .evaluateAll((cells) =>
          cells.map((cell) => (cell.textContent ?? "").replace(/[▲▼\s]/gu, "")),
        ),
    ).toEqual([
      "选择",
      "昵称",
      "角色",
      "账号状态",
      "额度状态",
      "5小时",
      "7天",
      "最近使用",
      "创建时间",
      "操作",
    ]);
    await expect(page.locator("tbody .avatar")).toHaveCount(20);
    await expect(page.locator(".account-trigger .avatar")).toBeVisible();
  });
});

test.describe("账号列表排序与筛选", () => {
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
});

test.describe("账号详情与启停", () => {
  test("详情展示字段并可停用账号", async ({ page }) => {
    const server = await mockAdminApi(page);
    server.state.accounts.find(
      (account) => account.accountId === server.accountIds.student,
    ).hasAvatar = true;
    await page.route("https://storage.example.test/avatar.png", (route) =>
      route.fulfill({
        status: 200,
        contentType: "image/png",
        body: Buffer.from(
          "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAusB9Y9Z0GQAAAAASUVORK5CYII=",
          "base64",
        ),
      }),
    );
    server.signInAs("ADMIN");
    await page.goto(`/accounts/${server.accountIds.student}`);
    await expect(page.getByRole("heading", { name: "账号详情" })).toBeVisible();
    await expect(page.getByText("student@example.test", { exact: true })).toBeVisible();
    await expect(page.getByRole("link", { name: "返回" })).toBeVisible();
    expect(await page.locator(".detail dt").allTextContents()).toEqual([
      "头像",
      "昵称",
      "邮箱",
      "角色",
      "教师资格状态",
      "账号状态",
      "创建时间",
      "更新时间",
    ]);
    await expect(page.locator(".detail .avatar-lg img")).toHaveAttribute(
      "src",
      "https://storage.example.test/avatar.png",
    );
    await page.getByRole("button", { name: "停用账号" }).click();
    const dialog = page.getByRole("dialog", { name: "确认停用账号？" });
    await expect(dialog).toContainText("student@example.test");
    await dialog.getByRole("button", { name: "取消" }).click();
    await expect(dialog).not.toBeVisible();
    await expect(page.getByRole("button", { name: "启用账号" })).toBeDisabled();
    await page.getByRole("button", { name: "停用账号" }).click();
    await page.getByRole("button", { name: "确认停用" }).click();
    await expect(page.getByText("已停用该账号。")).toBeVisible();
    await expect(page.locator(".detail-row").filter({ hasText: "账号状态" })).toContainText(
      "已停用",
    );
  });

  test("内容已更新时提示刷新后重试", async ({ page }) => {
    const server = await mockAdminApi(page);
    server.signInAs("ADMIN");
    await page.goto(`/accounts/${server.accountIds.student}`);
    await expect(page.getByRole("heading", { name: "账号详情" })).toBeVisible();
    await expect(page.getByText("student@example.test", { exact: true })).toBeVisible();
    server.bumpAccountRevision(server.accountIds.student);
    await page.getByRole("button", { name: "停用账号" }).click();
    await page.getByRole("button", { name: "确认停用" }).click();
    await expect(page.getByText("内容已更新，请刷新后重试。")).toBeVisible();
    await page.getByRole("button", { name: "刷新详情" }).click();
    await page.getByRole("button", { name: "停用账号" }).click();
    await page.getByRole("button", { name: "确认停用" }).click();
    await expect(page.getByText("已停用该账号。")).toBeVisible();
  });

  test("管理员目标的变更控件全部禁用", async ({ page }) => {
    const server = await mockAdminApi(page);
    server.signInAs("ADMIN");
    await page.goto(`/accounts/${server.accountIds.admin}`);
    const reason = page.getByLabel(/变更原因/);
    const disable = page.getByRole("button", { name: "停用账号" });
    const enable = page.getByRole("button", { name: "启用账号" });
    await expect(reason).toBeDisabled();
    await expect(reason).toHaveCSS("background-color", "rgb(246, 247, 249)");
    await expect(disable).toBeDisabled();
    await expect(disable).toHaveCSS("background-color", "rgb(246, 247, 249)");
    await expect(enable).toBeDisabled();
    await expect(enable).toHaveCSS("background-color", "rgb(246, 247, 249)");
    await expect(page.locator(".detail-row").filter({ hasText: "账号状态" })).toContainText(
      "已启用",
    );
  });
});
