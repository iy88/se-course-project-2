import { expect, test } from "@playwright/test";
import { mockAdminApi } from "./support/admin-api.mjs";

test.describe("教师资格审批", () => {
  test("待审列表与详情展示申请内容", async ({ page }) => {
    const server = await mockAdminApi(page);
    server.signInAs("ADMIN");
    await page.goto("/teacher-applications");
    await expect(page.getByRole("heading", { name: "教师资格申请" })).toBeVisible();
    await expect(page.locator("tbody tr")).toHaveCount(2);

    await page.getByLabel("申请状态").selectOption("PENDING");
    await page.getByRole("button", { name: "查询" }).click();
    await expect(page.locator("tbody tr")).toHaveCount(1);

    await page.getByRole("link", { name: "详情" }).click();
    await expect(page.getByRole("heading", { name: "申请详情" })).toBeVisible();
    await expect(page.locator(".detail-row").first()).toContainText("示例申请人");
    await expect(page.getByText("承担本学期的教学工作")).toBeVisible();
  });

  test("批准后申请状态更新且列表刷新", async ({ page }) => {
    const server = await mockAdminApi(page);
    server.signInAs("ADMIN");
    await page.goto(`/teacher-applications/${server.accountIds.pendingApplication}`);
    await page.getByRole("button", { name: "批准" }).click();
    await expect(page.getByText("已批准该申请。")).toBeVisible();
    await expect(page.locator(".detail-row").filter({ hasText: "状态" })).toContainText("已通过");

    await page.getByRole("link", { name: "返回申请列表" }).click();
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

  test("过期修订号提示刷新后重试", async ({ page }) => {
    const server = await mockAdminApi(page);
    server.signInAs("ADMIN");
    await page.goto(`/teacher-applications/${server.accountIds.pendingApplication}`);
    await expect(page.locator(".detail-row").filter({ hasText: "修订号" })).toContainText("1");
    server.bumpApplicationRevision(server.accountIds.pendingApplication);
    await page.getByRole("button", { name: "批准" }).click();
    await expect(page.getByText("数据已被其他操作更新，请刷新后重试。")).toBeVisible();
    await page.getByRole("button", { name: "刷新详情" }).click();
    await page.getByRole("button", { name: "批准" }).click();
    await expect(page.getByText("已批准该申请。")).toBeVisible();
  });
});
