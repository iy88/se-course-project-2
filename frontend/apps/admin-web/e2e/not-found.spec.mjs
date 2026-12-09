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

test("anonymous desktop 404 exposes the public sign-in link", async ({ page }) => {
  await page.setViewportSize({ width: 1280, height: 900 });
  await mockAdminApi(page);
  await page.goto("/accounts/unknown/path");

  const header = page.getByRole("banner");
  await expect(header.getByRole("heading", { name: "课笺", exact: true })).toBeVisible();
  await header.getByRole("link", { name: "登录", exact: true }).click();
  await expect(page).toHaveURL(/\/sign-in$/);
});

test("anonymous mobile 404 offers a hamburger menu with the public sign-in link", async ({
  page,
}) => {
  await page.setViewportSize({ width: 390, height: 844 });
  await mockAdminApi(page);
  await page.goto("/accounts/unknown/path");

  const trigger = page.getByRole("button", { name: "打开导航" });
  const drawer = page.getByRole("dialog", { name: "导航" });
  await trigger.focus();
  await page.keyboard.press("Enter");
  await expect(drawer.getByRole("link")).toHaveCount(1);
  await expect(drawer.getByRole("link", { name: "登录", exact: true })).toBeVisible();
  await page.keyboard.press("Escape");
  await expect(drawer).toBeHidden();
  await expect(trigger).toBeFocused();

  await trigger.click();
  await drawer.getByRole("link", { name: "登录", exact: true }).click();
  await expect(page).toHaveURL(/\/sign-in$/);
  await expect(drawer).toBeHidden();
});
