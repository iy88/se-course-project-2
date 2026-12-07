import { expect, test } from "@playwright/test";
import { createAccountDouble } from "./support/fake-account-api.mjs";

test("anonymous visitors keep the public entry and are sent to sign-in for guarded pages", async ({
  page,
}) => {
  const account = createAccountDouble();
  await account.attach(page);

  await page.goto("/");
  await expect(page.getByRole("heading", { name: "教学资料平台", level: 1 })).toBeVisible();

  await page.getByRole("link", { name: "打开教师工作区" }).click();
  await expect(page).toHaveURL(/\/login\?redirect=%2Fteacher$/);
  await expect(page.getByRole("heading", { name: "登录", level: 1 })).toBeVisible();
});

test("a direct deep link to a guarded page is refused until sign-in", async ({ page }) => {
  const account = createAccountDouble();
  await account.attach(page);

  await page.goto("/account");
  await expect(page).toHaveURL(/\/login\?redirect=%2Faccount$/);
  await expect(page.getByRole("heading", { name: "我的空间" })).toHaveCount(0);
});
