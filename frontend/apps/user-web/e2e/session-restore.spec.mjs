import { expect, test } from "@playwright/test";
import { createAccountDouble } from "./support/fake-account-api.mjs";
import { signOut } from "./support/session.mjs";

const main = (page) => page.getByRole("main");

test("refreshing a guarded page restores the identity", async ({ page }) => {
  const account = createAccountDouble();
  account.signInAs("student@example.test");
  await account.attach(page);

  await page.goto("/account");
  await expect(page.getByRole("heading", { name: "账号设置", level: 1 })).toBeVisible();

  await page.reload();
  await expect(page).toHaveURL(/\/account$/);
  await expect(main(page).getByText("示例学生")).toBeVisible();
});

test("signing out removes the identity and the guarded page cannot be reopened", async ({
  page,
}) => {
  const account = createAccountDouble();
  await account.attach(page);

  await page.goto("/login");
  await page.getByLabel("邮箱").fill("student@example.test");
  await page.getByLabel("密码").fill("mock-pass-1234");
  await page.getByRole("button", { name: "登录", exact: true }).click();
  await expect(page.getByRole("heading", { name: "学习空间" })).toBeVisible();

  await signOut(page, "示例学生");
  await expect(page).toHaveURL(/\/$/);
  await expect(main(page)).not.toContainText("示例学生");

  await page.goto("/account");
  await expect(page).toHaveURL(/\/login\?redirect=%2Faccount$/);

  await page.goBack();
  await expect(main(page)).not.toContainText("示例学生");
});

test("an unavailable identity check keeps guarded content hidden and offers a retry", async ({
  page,
}) => {
  const account = createAccountDouble();
  account.signInAs("student@example.test");
  account.fail({
    session: { status: 503, code: "AUTHENTICATION_UNAVAILABLE", message: "身份服务暂不可用。" },
  });
  await account.attach(page);

  await page.goto("/account");
  await expect(page.getByRole("heading", { name: "无法确认登录状态" })).toBeVisible();
  await expect(main(page)).not.toContainText("示例学生");
  await expect(page.getByRole("heading", { name: "账号设置", level: 1 })).toHaveCount(0);
  // The header shows no second prompt or retry for the same failure.
  await expect(page.getByRole("button", { name: "重试" })).toHaveCount(1);

  account.clearFailures();
  const panel = page
    .locator("section.status-card")
    .filter({ has: page.getByRole("heading", { name: "无法确认登录状态" }) });
  await panel.getByRole("button", { name: "重试" }).click();
  await expect(page.getByRole("heading", { name: "账号设置", level: 1 })).toBeVisible();
  await expect(main(page).getByText("示例学生")).toBeVisible();
});

test("a failed sign-out is not treated as success", async ({ page }) => {
  const account = createAccountDouble();
  account.signInAs("student@example.test");
  account.fail({
    signOut: { status: 503, code: "DEPENDENCY_UNAVAILABLE", message: "退出暂不可用。" },
  });
  await account.attach(page);

  await page.goto("/account");
  await signOut(page, "示例学生");
  await expect(page.locator('[data-sonner-toast][data-type="error"]').first()).toContainText(
    "退出未能确认，请重试。",
  );
  await expect(page).toHaveURL(/\/account$/);
});
