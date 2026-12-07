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

test("wrong credentials show the credential error and keep the visitor on the form", async ({
  page,
}) => {
  const account = createAccountDouble();
  await account.attach(page);

  await page.goto("/login");
  await fillCredentials(page, "student@example.test", "wrong-password-1");

  await expect(page.locator('[data-sonner-toast][data-type="error"]')).toContainText(
    "邮箱或密码不正确。",
  );
  await expect(page).toHaveURL(/\/login$/);
  await expect(refreshEntryButton(page)).toHaveCount(0);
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

test("an unavailable entry context keeps a retry control instead of a form", async ({ page }) => {
  const account = createAccountDouble();
  account.fail({
    entry: { status: 503, code: "DEPENDENCY_UNAVAILABLE", message: "入口服务暂不可用。" },
  });
  await account.attach(page);

  await page.goto("/login");
  await expect(page.getByText("登录服务暂不可用，请稍后重试。")).toBeVisible();
  await expect(page.getByRole("button", { name: "登录", exact: true })).toHaveCount(0);

  account.clearFailures();
  await refreshEntryButton(page).click();
  await expect(page.getByLabel("邮箱")).toBeVisible();
});

test("an expired entry token asks for fresh sign-in information", async ({ page }) => {
  const account = createAccountDouble();
  await account.attach(page);

  await page.goto("/login");
  account.fail({
    signIn: { status: 403, code: "CSRF_INVALID", message: "入口校验已失效。" },
  });
  await fillCredentials(page, "student@example.test", "mock-pass-1234");

  await expect(page.locator('[data-sonner-toast][data-type="error"]')).toContainText(
    "登录校验已失效",
  );
  await expect(refreshEntryButton(page)).toBeVisible();

  account.clearFailures();
  await refreshEntryButton(page).click();
  await expect(page.locator('[data-sonner-toast][data-type="error"]')).toHaveCount(0);
  await expect(page.getByLabel("邮箱")).toBeVisible();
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

test("a sign-in dependency failure is retryable and not reported as wrong credentials", async ({
  page,
}) => {
  const account = createAccountDouble();
  await account.attach(page);
  account.fail({
    signIn: {
      status: 503,
      code: "AUTHENTICATION_UNAVAILABLE",
      message: "身份服务暂不可用。",
    },
  });

  await page.goto("/login");
  await fillCredentials(page, "student@example.test", "mock-pass-1234");

  await expect(page.locator('[data-sonner-toast][data-type="error"]')).toContainText(
    "登录服务暂不可用，请稍后重试。",
  );
  await expect(page.getByRole("button", { name: "登录", exact: true })).toBeEnabled();
});
