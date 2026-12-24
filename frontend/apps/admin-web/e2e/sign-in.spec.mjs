import { loginExpiryTests } from "../../../e2e/support/login-expiry.mjs";
import { expectBackHeading } from "../../../e2e/support/back-heading.mjs";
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

  test("管理员可以从登录页找回密码并返回管理端登录", async ({ page }) => {
    await mockAdminApi(page);
    await page.goto("/sign-in");
    await page.getByRole("link", { name: "忘记密码？" }).click();
    await expect(page).toHaveURL(/\/forgot-password/);
    await expectBackHeading(page, "返回登录", "找回密码");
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

loginExpiryTests({
  path: "/sign-in",
  landing: "/accounts",
  setup: async (context) => (await mockAdminApi(context)).signedOutOnServer,
  submit: (page) => signIn(page, { navigate: false }),
});
