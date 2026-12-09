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
    await page.setViewportSize({ width: 390, height: 844 });
    const server = await mockAdminApi(page);
    server.signInAs("ADMIN");
    await page.goto("/invite-teacher");
    const row = page
      .getByRole("table", { name: "教师邀请记录" })
      .locator("tbody tr")
      .filter({ hasText: "expired.teacher@example.test" });
    await expect(row.getByText("已过期")).toBeVisible();
    const region = page.getByRole("region", { name: "教师邀请记录" });
    const cancel = row.getByRole("button", { name: "取消邀请" });
    await expect(row.getByRole("rowheader")).toContainText("expired.teacher@example.test");
    const regionBounds = await region.boundingBox();
    const actionBounds = await cancel.boundingBox();
    expect(await region.evaluate((element) => element.scrollLeft)).toBe(0);
    expect(actionBounds.x).toBeGreaterThanOrEqual(regionBounds.x);
    expect(actionBounds.x + actionBounds.width).toBeLessThanOrEqual(
      regionBounds.x + regionBounds.width,
    );
    for (const name of ["上一页", "下一页"]) {
      const button = page.getByRole("button", { name });
      await expect(button).toHaveCSS("white-space", "nowrap");
      await button.scrollIntoViewIfNeeded();
      await expect(button).toBeInViewport({ ratio: 1 });
    }
    await cancel.click();
    expect(await region.evaluate((element) => element.scrollLeft)).toBe(0);
    await page
      .getByRole("dialog", { name: "取消教师邀请？" })
      .getByRole("button", { name: "确认取消" })
      .click();
    await expect(row.getByText("已取消")).toBeVisible();
    await expect(row.getByRole("button", { name: "取消邀请" })).toHaveCount(0);
  });
});

test.describe("教师邀请取消并发", () => {
  test("取消请求未返回时不能关闭确认弹窗或开始另一笔操作", async ({ page }) => {
    const server = await mockAdminApi(page);
    server.signInAs("ADMIN");
    let release;
    const responseGate = new Promise((resolve) => {
      release = resolve;
    });
    await page.route("**/api/v1/admin/accounts/teachers/*/cancel", async (route) => {
      await responseGate;
      const invitation = server.state.invitations.find(
        (item) => item.email === "expired.teacher@example.test",
      );
      invitation.invitationStatus = "CANCELLED";
      invitation.cancellable = false;
      await route.fulfill({
        status: 200,
        contentType: "application/json",
        body: JSON.stringify({
          invitationId: "aaaaaaaa-aaaa-4aaa-8aaa-000000000003",
          email: "expired.teacher@example.test",
          invitationStatus: "CANCELLED",
          cancellable: false,
          createdAt: "2026-11-18T02:00:00Z",
          expiresAt: "2026-11-19T02:00:00Z",
        }),
      });
    });
    await page.goto("/invite-teacher");
    const row = page
      .getByRole("table", { name: "教师邀请记录" })
      .locator("tbody tr")
      .filter({ hasText: "expired.teacher@example.test" });
    await row.getByRole("button", { name: "取消邀请" }).click();
    const dialog = page.getByRole("dialog", { name: "取消教师邀请？" });
    await dialog.getByRole("button", { name: "确认取消" }).click();
    await expect(dialog.getByRole("button", { name: "正在取消…" })).toBeDisabled();
    await expect(dialog.getByRole("button", { name: "保持邀请" })).toBeDisabled();

    await page.keyboard.press("Escape");
    await expect(dialog).toBeVisible();
    await expect(dialog).toHaveAttribute("aria-busy", "true");

    release();
    await expect(dialog).toBeHidden();
    await expect(row.getByText("已取消")).toBeVisible();
  });
});
