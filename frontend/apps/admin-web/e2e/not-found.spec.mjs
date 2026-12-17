import { expect, test } from "@playwright/test";
import { mockAdminApi } from "./support/admin-api.mjs";
import { expectAccountList } from "./support/flow.mjs";

test("unknown URL shows 404 when identity is signed in", async ({ page }) => {
  const server = await mockAdminApi(page);
  server.signInAs("ADMIN");

  const identity = page.waitForResponse(/\/api\/v1\/account\/session$/);
  await page.goto("/accounts/unknown/path");
  expect((await identity).status()).toBe(200);
  await expect(page.getByRole("heading", { name: "页面未找到" })).toBeVisible();
  await expect(page).toHaveURL(/\/accounts\/unknown\/path$/);
  await expect(page.getByRole("link", { name: "返回", exact: true })).toHaveAttribute("href", "/");

  await page.goto("/accounts");
  await expectAccountList(page);
});
