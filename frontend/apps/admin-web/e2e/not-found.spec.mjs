import { expect, test } from "@playwright/test";
import { mockAdminApi } from "./support/admin-api.mjs";
import { expectAccountList } from "./support/flow.mjs";

for (const state of ["guest", "signed in", "unavailable"]) {
  test(`unknown URL shows 404 when identity is ${state}`, async ({ page }) => {
    const server = await mockAdminApi(page);
    if (state !== "guest") server.signInAs("ADMIN");
    if (state === "unavailable") {
      await page.route("**/api/v1/account/session", (route) =>
        route.fulfill({
          status: 503,
          json: { code: "AUTHENTICATION_UNAVAILABLE", message: "身份服务暂不可用。" },
        }),
      );
    }

    const identity = page.waitForResponse(/\/api\/v1\/account\/session$/);
    await page.goto("/accounts/unknown/path");
    expect((await identity).status()).toBe(
      { guest: 401, "signed in": 200, unavailable: 503 }[state],
    );
    await expect(page.getByRole("heading", { name: "页面未找到" })).toBeVisible();
    await expect(page).toHaveURL(/\/accounts\/unknown\/path$/);
    await expect(page.getByRole("link", { name: "返回", exact: true })).toHaveAttribute(
      "href",
      "/",
    );

    await page.goto("/accounts");
    if (state === "guest") await expect(page).toHaveURL(/\/sign-in\?redirect=%2Faccounts/);
    else if (state === "signed in") await expectAccountList(page);
    else {
      await expect(page.getByRole("heading", { name: "暂时无法确认登录状态" })).toBeVisible();
      await expect(page.locator("table.table")).toHaveCount(0);
    }
  });
}
