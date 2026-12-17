import { expect, test } from "@playwright/test";
import { mockAdminApi } from "./support/admin-api.mjs";

test.describe("教师资格审批", () => {
  test("待审列表与详情展示申请内容", async ({ page }) => {
    const server = await mockAdminApi(page);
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
    await page.goto("/teacher-applications");
    await expect(page.getByRole("heading", { name: "教师资格申请" })).toBeVisible();
    await expect(page.locator("tbody tr")).toHaveCount(2);
    await expect(page.locator(".pagination .page-size")).toBeVisible();
    await expect(page.getByLabel("排序")).toHaveCount(0);
    await expect(page.getByRole("columnheader", { name: /提交时间/ })).toBeVisible();
    await expect(page.getByRole("columnheader", { name: "来源" })).toHaveCount(0);
    expect(
      await page
        .locator("thead th")
        .evaluateAll((cells) =>
          cells.map((cell) => (cell.textContent ?? "").replace(/[▲▼\s]/gu, "")),
        ),
    ).toEqual(["昵称", "邮箱", "申请状态", "提交时间", "操作"]);
    await expect(page.locator("tbody .avatar")).toHaveCount(2);
    await expect(page.locator("tbody .avatar img")).toHaveCount(1);

    await page.getByLabel("申请状态").selectOption("PENDING");
    await page.getByRole("button", { name: "查询" }).click();
    await expect(page.locator("tbody tr")).toHaveCount(1);

    await page.getByRole("link", { name: "详情" }).click();
    await expect(page.getByRole("heading", { name: "申请详情" })).toBeVisible();
    await expect(page.locator(".detail .avatar-lg")).toBeVisible();
    expect(await page.locator(".detail dt").allTextContents()).toEqual([
      "头像",
      "昵称",
      "邮箱",
      "申请状态",
      "申请说明",
      "提交时间",
    ]);
    await expect(page.locator(".detail-row").filter({ hasText: "昵称" })).toContainText(
      "示例申请人",
    );
    await expect(page.getByText("承担本学期的教学工作")).toBeVisible();
  });
});

test.describe("教师资格审批", () => {
  test("批准后申请状态更新且列表刷新", async ({ page }) => {
    const server = await mockAdminApi(page);
    server.signInAs("ADMIN");
    await page.goto(`/teacher-applications/${server.accountIds.pendingApplication}`);
    await page.getByRole("button", { name: "批准" }).click();
    await expect(page.getByText("已批准该申请。")).toBeVisible();
    await expect(page.locator(".detail-row").filter({ hasText: "状态" })).toContainText("已通过");

    await page.getByRole("link", { name: "返回" }).click();
    await expect(page.locator("tbody tr").first()).toContainText("已通过");
  });

  test("驳回理由在展开后必填，取消回到只读状态", async ({ page }) => {
    const server = await mockAdminApi(page);
    server.signInAs("ADMIN");
    await page.goto(`/teacher-applications/${server.accountIds.pendingApplication}`);
    await expect(page.getByLabel(/驳回理由/)).toHaveCount(0);

    await page.getByRole("button", { name: "驳回" }).click();
    await expect(page.getByLabel(/驳回理由/)).toBeVisible();
    await page.getByRole("button", { name: "确认驳回" }).click();
    await expect(page.getByText("请填写驳回理由（1—500 字）。")).toBeVisible();
    await expect(page.locator(".detail-row").filter({ hasText: "状态" })).toContainText("待审核");

    await page.getByRole("button", { name: "取消" }).click();
    await expect(page.getByLabel(/驳回理由/)).toHaveCount(0);
    await expect(page.getByRole("button", { name: "批准" })).toBeVisible();
  });

  test("带理由驳回后记录理由", async ({ page }) => {
    const server = await mockAdminApi(page);
    server.signInAs("ADMIN");
    await page.goto(`/teacher-applications/${server.accountIds.pendingApplication}`);
    await page.getByRole("button", { name: "驳回" }).click();
    await page.getByLabel(/驳回理由/).fill("请补充任教情况");
    await page.getByRole("button", { name: "确认驳回" }).click();
    await expect(page.getByText("已驳回该申请。")).toBeVisible();
    await expect(page.getByText("请补充任教情况")).toBeVisible();
    await expect(page.locator(".detail-row").filter({ hasText: "状态" })).toContainText("已驳回");
  });
});
