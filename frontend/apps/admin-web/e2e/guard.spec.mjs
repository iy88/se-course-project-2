import { expect, test } from "@playwright/test";
import { mockAdminApi } from "./support/admin-api.mjs";
import {
  expectAccountList,
  managementContentSeen,
  signIn,
  watchForManagementContent,
} from "./support/flow.mjs";

test.describe("管理级守卫", () => {
  test("匿名深链被引导到登录页", async ({ page }) => {
    await mockAdminApi(page);
    await page.goto("/accounts");
    await expect(page.getByRole("heading", { name: "管理员登录" })).toBeVisible();
    await expect(page).toHaveURL(/\/sign-in/);
    await expect(page.locator("table.table")).toHaveCount(0);
  });

  test("已登录的学生被拒绝且不闪现管理内容", async ({ page }) => {
    const server = await mockAdminApi(page);
    server.signInAs("STUDENT");
    await watchForManagementContent(page);
    await page.goto("/accounts");
    await expect(page.getByRole("heading", { name: "当前身份没有管理端权限" })).toBeVisible();
    await expect(page).toHaveURL(/\/forbidden/);
    expect(await managementContentSeen(page)).toBe(false);
  });

  test("已登录的教师同样被拒绝", async ({ page }) => {
    const server = await mockAdminApi(page);
    server.signInAs("TEACHER");
    await watchForManagementContent(page);
    await page.goto("/teacher-applications");
    await expect(page.getByRole("heading", { name: "当前身份没有管理端权限" })).toBeVisible();
    expect(await managementContentSeen(page)).toBe(false);
  });

  test("管理员可直达管理入口并在刷新后恢复身份", async ({ page }) => {
    await mockAdminApi(page);
    await signIn(page);
    await expectAccountList(page);
    await page.reload();
    await expectAccountList(page);
  });

  test("身份依赖故障不放行，重试后进入", async ({ page }) => {
    const server = await mockAdminApi(page);
    server.signInAs("ADMIN");
    server.failOnce("session", {
      status: 503,
      code: "AUTHENTICATION_UNAVAILABLE",
      message: "身份服务暂不可用。",
    });
    await page.goto("/accounts");
    await expect(page.getByRole("heading", { name: "身份服务暂不可用" })).toBeVisible();
    await expect(page.locator("table.table")).toHaveCount(0);
    await page.getByRole("button", { name: "重试" }).first().click();
    await expectAccountList(page);
  });
});
