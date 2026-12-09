import { expect, test } from "@playwright/test";
import { mockAdminApi } from "./support/admin-api.mjs";

test.describe("教师邀请", () => {
  test("提交邀请后列表立即出现该邀请", async ({ page }) => {
    const server = await mockAdminApi(page);
    server.signInAs("ADMIN");
    await page.goto("/invite-teacher");
    await expect(page.getByRole("heading", { name: "邀请教师" })).toBeVisible();
    await page.getByLabel("教师邮箱").fill("new.teacher@example.test");
    await page.getByRole("button", { name: "提交邀请" }).click();
    // A-12B answers 202: the request is accepted, the mail is delivered asynchronously.
    await expect(page.getByText("邀请已提交。")).toBeVisible();
    const table = page.getByRole("table", { name: "教师邀请记录" });
    await expect(table.getByText("new.teacher@example.test")).toBeVisible();
    await expect(table.getByText("待激活").first()).toBeVisible();
  });

  test("邀请列表默认展示全部状态并支持筛选", async ({ page }) => {
    const server = await mockAdminApi(page);
    server.signInAs("ADMIN");
    await page.goto("/invite-teacher");
    const table = page.getByRole("table", { name: "教师邀请记录" });
    await expect(table.getByText("待激活")).toBeVisible();
    await expect(table.getByText("已激活")).toBeVisible();
    await expect(table.getByText("已过期")).toBeVisible();
    await expect(table.getByText("已取消")).toBeVisible();

    await page.getByLabel("邀请状态").selectOption("EXPIRED");
    await page.getByRole("button", { name: "查询" }).click();
    await expect(page).toHaveURL(/invitationStatus=EXPIRED/);
    await expect(table.getByText("expired.teacher@example.test")).toBeVisible();
    await expect(table.getByText("pending.teacher@example.test")).toHaveCount(0);
  });

  test("已存在账号的邮箱不能重复邀请", async ({ page }) => {
    const server = await mockAdminApi(page);
    server.signInAs("ADMIN");
    await page.goto("/invite-teacher");
    await page.getByLabel("教师邮箱").fill("student@example.test");
    await page.getByRole("button", { name: "提交邀请" }).click();
    await expect(page.getByText("该邮箱已有账号，不能重复邀请。")).toBeVisible();
  });

  test("教师邀请页不替收件人重发链接", async ({ page }) => {
    const server = await mockAdminApi(page);
    server.signInAs("ADMIN");
    await page.goto("/invite-teacher");
    // A-18 is a public recipient action; operators do not replace a pending link.
    await expect(page.getByRole("button", { name: /重发/ })).toHaveCount(0);
  });

  test("管理员确认后可以取消待激活的教师邀请", async ({ page }) => {
    const server = await mockAdminApi(page);
    server.signInAs("ADMIN");
    await page.goto("/invite-teacher");
    const row = page
      .getByRole("table", { name: "教师邀请记录" })
      .locator("tbody tr")
      .filter({ hasText: "pending.teacher@example.test" });
    await row.getByRole("button", { name: "取消邀请" }).click();
    const dialog = page.getByRole("dialog", { name: "取消教师邀请？" });
    await expect(dialog).toBeVisible();
    await expect(dialog).toContainText("取消后旧链接将不能激活或补发");
    await expect(dialog.getByRole("button", { name: "保持邀请" })).toBeFocused();
    await dialog.getByRole("button", { name: "保持邀请" }).click();
    await expect(dialog).toBeHidden();
    await row.getByRole("button", { name: "取消邀请" }).click();
    await dialog.getByRole("button", { name: "确认取消" }).click();
    await expect(row.getByText("已取消")).toBeVisible();
    await expect(row.getByRole("button", { name: "取消邀请" })).toHaveCount(0);
  });

  test("仍可补发的过期邀请也能从管理端取消", async ({ page }) => {
    const server = await mockAdminApi(page);
    server.signInAs("ADMIN");
    await page.goto("/invite-teacher");
    const row = page
      .getByRole("table", { name: "教师邀请记录" })
      .locator("tbody tr")
      .filter({ hasText: "expired.teacher@example.test" });
    await expect(row.getByText("已过期")).toBeVisible();
    await row.getByRole("button", { name: "取消邀请" }).click();
    await page
      .getByRole("dialog", { name: "取消教师邀请？" })
      .getByRole("button", { name: "确认取消" })
      .click();
    await expect(row.getByText("已取消")).toBeVisible();
    await expect(row.getByRole("button", { name: "取消邀请" })).toHaveCount(0);
  });
});
