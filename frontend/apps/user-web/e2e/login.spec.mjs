import { loginExpiryTests } from "../../../e2e/support/login-expiry.mjs";
import { expect, test } from "@playwright/test";
import { createAccountDouble } from "./support/fake-account-api.mjs";

async function fillCredentials(page, email, password) {
  await page.getByLabel("邮箱").fill(email);
  await page.getByLabel("密码").fill(password);
  await page.getByRole("button", { name: "登录", exact: true }).click();
}

const refreshEntryButton = (page) => page.getByRole("button", { name: "重新获取登录信息" });

test("a valid account signs in and lands on its entry page", async ({ page }) => {
  const account = createAccountDouble();
  await account.attach(page);

  await page.goto("/login");
  await fillCredentials(page, "student@example.test", "mock-pass-1234");

  await expect(page).toHaveURL(/\/dashboard$/);
  await expect(page.getByRole("heading", { name: "学习空间", level: 1 })).toBeVisible();
  await expect(page.getByRole("button", { name: "账号菜单：示例学生" })).toBeVisible();
});

test("a disabled account is refused with its own message", async ({ page }) => {
  const account = createAccountDouble();
  await account.attach(page);

  await page.goto("/login");
  await fillCredentials(page, "disabled@example.test", "mock-pass-1234");

  await expect(page.locator('[data-sonner-toast][data-type="error"]')).toContainText(
    "该账号已停用，无法登录。",
  );
  await expect(page).toHaveURL(/\/login$/);
  await expect(refreshEntryButton(page)).toHaveCount(0);
});

test("a rate-limited sign-in shows the retry window without estimating it", async ({ page }) => {
  const account = createAccountDouble();
  await account.attach(page);
  account.fail({
    signIn: {
      status: 429,
      code: "ACCOUNT_ENTRY_RATE_LIMITED",
      message: "尝试次数过多。",
      retryAfterSeconds: 7,
    },
  });

  await page.goto("/login");
  await fillCredentials(page, "student@example.test", "mock-pass-1234");

  await expect(page.locator('[data-sonner-toast][data-type="error"]')).toContainText(
    "请 7 秒后再试。",
  );
  await expect(page.getByRole("button", { name: "登录", exact: true })).toBeEnabled();
  await expect(refreshEntryButton(page)).toHaveCount(0);
});

loginExpiryTests({
  path: "/login",
  landing: "/dashboard",
  setup: async (context) => {
    const account = createAccountDouble();
    await account.attach(context);
    return () => {
      account.state.signedInEmail = null;
      account.state.issuedAt = null;
    };
  },
  submit: (page) => fillCredentials(page, "student@example.test", "mock-pass-1234"),
});
