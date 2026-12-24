import { expect, test } from "@playwright/test";

const entryPath = "**/api/v1/account/entry-context";
const sessionPath = "**/api/v1/account/session";

export function loginExpiryTests({ path, setup, submit, landing }) {
  test("登录页停留至入口过期后自动换令牌，仅重试一次", async ({ page }) => {
    await setup(page.context());
    const tokens = [];
    let entries = 0;
    await page.route(entryPath, (route) => {
      if (++entries > 1) return route.fallback();
      return route.fulfill({
        json: {
          csrfToken: "expired-entry",
          expiresAt: new Date(Date.now() + 1000).toISOString(),
          limits: { passwordMinLength: 12, passwordMaxLength: 256 },
        },
      });
    });
    await page.route(sessionPath, (route) => {
      const request = route.request();
      if (request.method() === "POST") tokens.push(request.headers()["x-csrf-token"]);
      return route.fallback();
    });
    await page.clock.install();
    await page.goto(path);
    await expect(page.getByLabel("密码")).toBeEnabled();
    await page.clock.fastForward("31:00");
    await submit(page);
    await expect(page).toHaveURL((url) => url.pathname === landing);
    expect(entries).toBe(2);
    expect(tokens).toEqual(["expired-entry", expect.any(String)]);
    expect(tokens[1]).not.toBe(tokens[0]);
  });

  test("连续两次入口失效后停止重试并保留表单", async ({ page }) => {
    await setup(page.context());
    let attempts = 0;
    await page.route(sessionPath, (route) => {
      if (route.request().method() !== "POST") return route.fallback();
      attempts++;
      return route.fulfill({ status: 403, json: { code: "CSRF_INVALID", message: "入口已失效" } });
    });
    await page.goto(path);
    await submit(page);
    await expect(page.locator('[data-sonner-toast][data-type="error"]')).toContainText("失效");
    await expect(page.getByLabel("密码")).toHaveValue("mock-pass-1234");
    expect(attempts).toBe(2);
  });

  for (const newTab of [false, true]) {
    test(`会话过期保留旧 Cookie 后在${newTab ? "新" : "原"}标签页重新登录`, async ({
      page,
      context,
    }) => {
      const expire = await setup(context);
      await page.goto(path);
      await submit(page);
      await expect(page).toHaveURL((url) => url.pathname === landing);
      const url = "https://" + new URL(page.url()).host + "/";
      await context.addCookies(
        ["session", "csrf"].map((key) => ({
          name: "__Host-p2_" + key,
          value: "old-" + key,
          url,
          secure: true,
          httpOnly: key === "session",
        })),
      );
      expire();
      const target = newTab ? await context.newPage() : page;
      const unauthorized = target.waitForResponse(
        (response) => response.url().endsWith("/account/session") && response.status() === 401,
      );
      await target.goto(landing);
      await unauthorized;
      await expect(target.getByLabel("密码")).toBeEnabled();
      expect(await target.evaluate(() => document.cookie)).toContain("__Host-p2_csrf=old-csrf");
      const posts = [];
      target.on("request", (request) => {
        if (request.method() === "POST" && request.url().endsWith("/account/session")) {
          posts.push(request.headers()["x-csrf-token"]);
        }
      });
      await submit(target);
      await expect(target).toHaveURL((url) => url.pathname === landing);
      expect(posts).toHaveLength(1);
      expect(posts[0]).not.toBe("old-csrf");
    });
  }
}
