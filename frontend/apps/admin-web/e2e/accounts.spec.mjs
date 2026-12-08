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
    ).toEqual(["昵称", "邮箱", "角色", "教师资格状态", "账号状态", "创建时间", "操作"]);
    await expect(page.locator("tbody .avatar")).toHaveCount(20);
    await expect(page.locator(".app-identity .avatar")).toBeVisible();
  });
});

test.describe("管理导航", () => {
  test("管理导航复用产品导航并支持移动菜单", async ({ page }) => {
    const server = await mockAdminApi(page);
    server.signInAs("ADMIN");
    await page.goto("/accounts");
    await expectAccountList(page);

    const navigation = page.getByRole("navigation", { name: "管理功能" });
    const accounts = navigation.getByRole("link", { name: "账号" });
    await expect(navigation).toHaveClass(/site-navigation/);
    await expect(accounts).toHaveAttribute("aria-current", "page");
    expect(await accounts.evaluate((element) => getComputedStyle(element).textDecorationLine)).toBe(
      "none",
    );
    await expect(page.locator(".site-brand")).toContainText("管理端");

    await page.setViewportSize({ width: 390, height: 844 });
    await expect(navigation).toBeHidden();
    const drawerTrigger = page.getByRole("button", { name: "打开导航" });
    const brand = page.locator(".site-brand");
    const brandBox = await brand.boundingBox();
    const triggerBox = await drawerTrigger.boundingBox();
    expect(Math.abs(brandBox.x + brandBox.width / 2 - 195)).toBeLessThan(2);
    expect(triggerBox.x + triggerBox.width).toBeLessThan(brandBox.x);
    await drawerTrigger.click();
    const menu = page.getByRole("dialog", { name: "导航" });
    await expect(menu.getByRole("link", { name: "账号" })).toHaveAttribute("aria-current", "page");
    await menu.getByRole("link", { name: "教师资格" }).click();
    await expect(page).toHaveURL(/\/teacher-applications/);
    await expect(menu).toBeHidden();
  });
});

test.describe("账号列表排序与筛选", () => {
  test("表头排序先在前端执行，刷新后才重新请求后端", async ({ page }) => {
    const server = await mockAdminApi(page);
    server.signInAs("ADMIN");
    await page.goto("/accounts");
    await expectAccountList(page);

    const requests = [];
    page.on("request", (request) => {
      if (new URL(request.url()).pathname.endsWith("/admin/accounts")) requests.push(request.url());
    });
    await page.getByRole("button", { name: "刷新" }).click();
    await expect.poll(() => requests.length).toBe(1);
    await expectAccountList(page);
    requests.length = 0;

    const names = page.locator("tbody .identity-cell > span:last-child");
    const original = await names.allTextContents();
    await page.getByRole("button", { name: "昵称升序" }).click();
    const ascending = await names.allTextContents();
    expect(
      await page.evaluate(
        (values) =>
          values.every(
            (value, index) => index === 0 || values[index - 1].localeCompare(value, "zh-CN") <= 0,
          ),
        ascending,
      ),
    ).toBe(true);
    expect(ascending).not.toEqual(original);
    await expect(page).toHaveURL(/sort=displayName%2Casc/);
    await expect(page.getByRole("columnheader", { name: /昵称/ })).toHaveAttribute(
      "aria-sort",
      "ascending",
    );
    expect(requests).toHaveLength(0);

    await page.getByRole("button", { name: "昵称升序" }).click();
    await expect(names).toHaveText(original);
    await expect(page).not.toHaveURL(/sort=/);
    await page.getByRole("button", { name: "昵称升序" }).click();
    await expect(page).toHaveURL(/sort=displayName%2Casc/);
    await page.getByRole("button", { name: "刷新" }).click();
    await expect(page).toHaveURL(/sort=displayName%2Casc/);
    await expect.poll(() => requests.length).toBe(1);
    expect(new URL(requests[0]).searchParams.get("sort")).toBe("displayName,asc");

    await page.getByRole("button", { name: "创建时间降序" }).click();
    await expect(page).toHaveURL(/sort=createdAt%2Cdesc/);
    expect(requests).toHaveLength(1);
    await page.getByRole("button", { name: "创建时间降序" }).click();
    await expect(page).not.toHaveURL(/sort=/);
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
    await expect(page.getByText("student@example.test")).toBeVisible();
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
    await expect(page.getByText("student@example.test")).toBeVisible();
    server.bumpAccountRevision(server.accountIds.student);
    await page.getByRole("button", { name: "停用账号" }).click();
    await expect(page.getByText("内容已更新，请刷新后重试。")).toBeVisible();
    await page.getByRole("button", { name: "刷新详情" }).click();
    await page.getByRole("button", { name: "停用账号" }).click();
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
