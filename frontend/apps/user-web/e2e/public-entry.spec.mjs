import { expect, test } from "@playwright/test";
import { createAccountDouble } from "./support/fake-account-api.mjs";
import { createDiscoveryDouble } from "./support/fake-discovery-api.mjs";

test("the public entry offers one primary sign-in and no unearned entries", async ({ page }) => {
  const account = createAccountDouble();
  const discovery = createDiscoveryDouble();
  await account.attach(page);
  await discovery.attach(page);

  await page.goto("/");
  await expect(page.getByRole("heading", { name: "选一门课，开始学", level: 1 })).toBeVisible();

  const main = page.getByRole("main");
  await expect(main.getByRole("link", { name: "浏览课程" })).toHaveCount(1);
  await expect(page.getByRole("banner").getByRole("link", { name: "登录" })).toHaveCount(1);
  await expect(main.getByRole("link", { name: "教师工作区" })).toHaveCount(0);
  await expect(main.getByRole("link", { name: "查看审核状态" })).toHaveCount(0);

  await page.goto("/login");
  await expect(page.getByRole("heading", { name: "登录", level: 1 })).toBeVisible();
});

test("a direct deep link to a guarded page is refused until sign-in", async ({ page }) => {
  const account = createAccountDouble();
  const discovery = createDiscoveryDouble();
  await account.attach(page);
  await discovery.attach(page);

  await page.goto("/teacher");
  await expect(page).toHaveURL(/\/login\?redirect=%2Fteacher$/);
  await expect(page.getByRole("heading", { name: "教师工作区", level: 1 })).toHaveCount(0);
});

test("the refusal page requires a restored identity", async ({ page }) => {
  const account = createAccountDouble();
  const discovery = createDiscoveryDouble();
  await account.attach(page);
  await discovery.attach(page);

  await page.goto("/forbidden");
  await expect(page).toHaveURL(/\/login\?redirect=%2Fforbidden$/);
  await expect(page.getByRole("heading", { name: "当前账号无法访问此页面" })).toHaveCount(0);
});
