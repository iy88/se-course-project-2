import { expect, test } from "@playwright/test";
import { mockAdminApi } from "./support/admin-api.mjs";
import { DISABLED_EMAIL, expectAccountList, signIn } from "./support/flow.mjs";

test.describe("管理端登录", () => {
  test("管理员登录后进入账号列表", async ({ page }) => {
    await mockAdminApi(page);
    await signIn(page);
    await expectAccountList(page);
    await expect(page).toHaveURL(/\/accounts/);
    await expect(page.getByRole("navigation", { name: "管理功能" })).toBeVisible();
  });

  test("错误密码停留在登录页并显示凭据错误", async ({ page }) => {
    await mockAdminApi(page);
    await page.goto("/sign-in");
    const form = page.locator("form");
    await expect(form).toBeVisible();
    const position = await form.boundingBox();
    await signIn(page, { password: "definitely-wrong" });
    const notification = page.getByRole("region", { name: "通知" });
    await expect(notification.getByText("邮箱或密码不正确。")).toBeVisible();
    await expect(page.getByLabel("密码")).toHaveValue("definitely-wrong");
    await expect.poll(() => form.boundingBox()).toEqual(position);
    await expect(page.getByRole("heading", { name: "管理员登录" })).toBeVisible();
    await expect(page.locator("table.table")).toHaveCount(0);
  });

  test("停用账号不能进入管理端", async ({ page }) => {
    await mockAdminApi(page);
    await signIn(page, { email: DISABLED_EMAIL });
    await expect(page.getByText("该账号已停用，不能进入管理端。")).toBeVisible();
    await expect(page.locator("table.table")).toHaveCount(0);
  });

  test("限流显示等待时间且不自动重放", async ({ page }) => {
    const server = await mockAdminApi(page);
    server.failOnce("signIn", {
      status: 429,
      code: "ACCOUNT_ENTRY_RATE_LIMITED",
      message: "请求过于频繁。",
      retryAfterSeconds: 30,
    });
    await signIn(page);
    await expect(page.getByText(/约 30 秒后可重试/)).toBeVisible();
    await expect(page.getByRole("button", { name: "登录" })).toBeEnabled();
  });

  test("登录暂时无法完成时显示可重试状态", async ({ page }) => {
    const server = await mockAdminApi(page);
    server.failOnce("signIn", {
      status: 503,
      code: "AUTHENTICATION_UNAVAILABLE",
      message: "身份服务暂不可用。",
    });
    await signIn(page);
    await expect(page.getByText("暂时无法确认登录状态，请重试。").first()).toBeVisible();
    await expect(page.getByRole("heading", { name: "管理员登录" })).toBeVisible();
  });

  test("入口上下文故障时提示并可重试", async ({ page }) => {
    const server = await mockAdminApi(page);
    server.failOnce("entry", {
      status: 503,
      code: "DEPENDENCY_UNAVAILABLE",
      message: "入口服务不可用。",
    });
    await page.goto("/sign-in");
    await expect(page.getByText("当前操作暂不可用，请稍后重试。")).toBeVisible();
    await page.getByRole("button", { name: "重试" }).click();
    await expect(page.getByText("当前操作暂不可用，请稍后重试。")).toHaveCount(0);
    await signIn(page);
    await expectAccountList(page);
  });

  test("管理员可以从登录页找回密码并返回管理端登录", async ({ page }) => {
    await mockAdminApi(page);
    await page.goto("/sign-in");
    await page.getByRole("link", { name: "忘记密码？" }).click();
    await expect(page).toHaveURL(/\/forgot-password/);
    await page.getByRole("link", { name: "返回登录" }).click();
    await expect(page.getByRole("heading", { name: "管理员登录" })).toBeVisible();
    await page.getByRole("link", { name: "忘记密码？" }).click();
    await page.getByLabel("邮箱").fill("admin@example.test");
    await page.getByRole("button", { name: "发送验证码" }).click();
    await expect(page.getByText(/验证码发送请求已提交/)).toBeVisible();
    await page.getByLabel("验证码").fill("123456");
    await page.getByLabel("新密码", { exact: true }).fill("new-admin-password");
    await page.getByLabel("确认密码", { exact: true }).fill("new-admin-password");
    await page.getByRole("button", { name: "重置密码" }).click();
    await expect(page).toHaveURL(/\/sign-in(?:\?|$)/);
    await expect(page.getByRole("heading", { name: "管理员登录" })).toBeVisible();
  });
});
