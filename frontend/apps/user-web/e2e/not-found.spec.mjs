import { expect, test } from "@playwright/test";
import { createAccountDouble } from "./support/fake-account-api.mjs";

for (const state of ["guest", "signed in", "unavailable"]) {
  test(`unknown URL shows 404 when identity is ${state}`, async ({ page }) => {
    const account = createAccountDouble();
    if (state !== "guest") account.signInAs("student@example.test");
    if (state === "unavailable") {
      account.fail({
        session: { status: 503, code: "AUTHENTICATION_UNAVAILABLE", message: "身份服务暂不可用。" },
      });
    }
    await account.attach(page);

    const identity = page.waitForResponse(/\/api\/v1\/account\/session$/);
    await page.goto("/account/unknown/path");
    expect((await identity).status()).toBe(
      { guest: 401, "signed in": 200, unavailable: 503 }[state],
    );
    await expect(page.getByRole("heading", { name: "页面未找到" })).toBeVisible();
    await expect(page).toHaveURL(/\/account\/unknown\/path$/);
    await expect(page.getByRole("link", { name: "返回", exact: true })).toHaveAttribute(
      "href",
      "/",
    );

    await page.goto("/account");
    if (state === "guest") await expect(page).toHaveURL(/\/login\?redirect=%2Faccount$/);
    else if (state === "signed in") {
      await expect(page.getByRole("heading", { name: "账号设置", level: 1 })).toBeVisible();
    } else {
      await expect(page.getByRole("heading", { name: "无法确认登录状态" })).toBeVisible();
    }
  });
}
