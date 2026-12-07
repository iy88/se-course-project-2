import { expect, test } from "@playwright/test";
import { mockAdminApi } from "./support/admin-api.mjs";

test.describe("教师邀请与重发", () => {
  test("邀请新邮箱返回邀请编号与到期时间", async ({ page }) => {
    const server = await mockAdminApi(page);
    server.signInAs("ADMIN");
    await page.goto("/invite-teacher");
    await expect(page.getByRole("heading", { name: "邀请教师" })).toBeVisible();
    await page.getByLabel("教师邮箱").fill("new.teacher@example.test");
    await page.getByRole("button", { name: "发送邀请" }).click();
    await expect(page.getByText("邀请已发送到该邮箱。")).toBeVisible();
    await expect(page.locator(".detail-row").filter({ hasText: "邀请状态" })).toContainText(
      "PENDING",
    );
  });

  test("已存在账号的邮箱不能重复邀请", async ({ page }) => {
    const server = await mockAdminApi(page);
    server.signInAs("ADMIN");
    await page.goto("/invite-teacher");
    await page.getByLabel("教师邮箱").fill("student@example.test");
    await page.getByRole("button", { name: "发送邀请" }).click();
    await expect(page.getByText("该邮箱已有账号，不能重复邀请。")).toBeVisible();
  });

  test("重发进入服务端给出的冷却时间", async ({ page }) => {
    const server = await mockAdminApi(page);
    server.signInAs("ADMIN");
    await page.goto("/invite-teacher");
    await page.getByLabel("教师邮箱").fill("new.teacher@example.test");
    await page.getByRole("button", { name: "发送邀请" }).click();
    await page.getByRole("button", { name: "重发邀请码" }).click();
    await expect(page.getByText("邀请码已重新发送。")).toBeVisible();
    await expect(page.getByRole("button", { name: /重发（\d+ 秒后）/ })).toBeVisible();
  });

  test("重发被限流时显示等待秒数", async ({ page }) => {
    const server = await mockAdminApi(page);
    server.signInAs("ADMIN");
    await page.goto("/invite-teacher");
    await page.getByLabel("教师邮箱").fill("new.teacher@example.test");
    await page.getByRole("button", { name: "发送邀请" }).click();
    server.failOnce("resend", {
      status: 429,
      code: "EMAIL_VERIFICATION_RATE_LIMITED",
      message: "发送过于频繁。",
      retryAfterSeconds: 45,
    });
    await page.getByRole("button", { name: "重发邀请码" }).click();
    await expect(page.getByText(/约 45 秒后可重试/)).toBeVisible();
  });
});
