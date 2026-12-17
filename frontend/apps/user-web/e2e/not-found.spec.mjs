import { expect, test } from "@playwright/test";
import { createAccountDouble } from "./support/fake-account-api.mjs";

test("unknown URL shows 404 when identity is signed in", async ({ page }) => {
  const account = createAccountDouble();
  account.signInAs("student@example.test");
  await account.attach(page);

  const identity = page.waitForResponse(/\/api\/v1\/account\/session$/);
  await page.goto("/account/unknown/path");
  expect((await identity).status()).toBe(200);
  await expect(page.getByRole("heading", { name: "页面未找到" })).toBeVisible();
  await expect(page).toHaveURL(/\/account\/unknown\/path$/);
  await expect(page.getByRole("link", { name: "返回", exact: true })).toHaveAttribute("href", "/");

  await page.goto("/account");
  await expect(page.getByRole("heading", { name: "账号设置", level: 1 })).toBeVisible();
});
