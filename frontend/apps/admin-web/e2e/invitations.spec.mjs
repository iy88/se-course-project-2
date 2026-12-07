import { expect, test } from "@playwright/test";
import { mockAdminApi } from "./support/admin-api.mjs";

test.describe("教师邀请", () => {
  test("提交邀请后返回邀请编号与到期时间", async ({ page }) => {
    const server = await mockAdminApi(page);
    server.signInAs("ADMIN");
    await page.goto("/invite-teacher");
    await expect(page.getByRole("heading", { name: "邀请教师" })).toBeVisible();
    await page.getByLabel("教师邮箱").fill("new.teacher@example.test");
    await page.getByRole("button", { name: "提交邀请" }).click();
    // A-12 answers 202: the request is accepted, the mail is delivered asynchronously.
    await expect(page.getByText("邀请已提交。")).toBeVisible();
    await expect(page.locator(".detail-row").filter({ hasText: "邀请状态" })).toContainText(
      "待激活",
    );
    await expect(page.locator(".detail-row").filter({ hasText: "到期时间" })).toContainText(
      "(UTC+8)",
    );
  });

  test("已存在账号的邮箱不能重复邀请", async ({ page }) => {
    const server = await mockAdminApi(page);
    server.signInAs("ADMIN");
    await page.goto("/invite-teacher");
    await page.getByLabel("教师邮箱").fill("student@example.test");
    await page.getByRole("button", { name: "提交邀请" }).click();
    await expect(page.getByText("该邮箱已有账号，不能重复邀请。")).toBeVisible();
  });

  test("管理端不提供代收件人重发验证码", async ({ page }) => {
    const server = await mockAdminApi(page);
    server.signInAs("ADMIN");
    await page.goto("/invite-teacher");
    // The entry context that authorises A-18 belongs to the browser that activates the invitation.
    await expect(page.getByRole("button", { name: /重发/ })).toHaveCount(0);
  });
});
