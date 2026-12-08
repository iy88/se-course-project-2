import { expect, test } from "@playwright/test";
import { createAccountDouble } from "./support/fake-account-api.mjs";
import { accountMenuTrigger, openAccountMenu, signOut } from "./support/session.mjs";

// Touch is enabled so the narrow-screen case can use a real tap instead of a mouse click.
test.use({ hasTouch: true });

async function signIn(page, email) {
  await page.goto("/login");
  await page.getByLabel("邮箱").fill(email);
  await page.getByLabel("密码").fill("mock-pass-1234");
  await page.getByRole("button", { name: "登录", exact: true }).click();
}

test("hovering the avatar opens the account menu and reaches account settings", async ({
  page,
}) => {
  const account = createAccountDouble();
  await account.attach(page);
  await signIn(page, "student@example.test");
  await page.waitForURL(/\/dashboard$/);
  await page.goto("/");

  const menu = await openAccountMenu(page, "示例学生");
  await expect(menu.getByText("student@example.test")).toBeVisible();
  await expect(menu.getByText("学生", { exact: true })).toBeVisible();

  await menu.getByRole("link", { name: "账号设置" }).click();
  await expect(page).toHaveURL(/\/account$/);
  await expect(page.getByRole("heading", { name: "账号设置", level: 1 })).toBeVisible();
  await expect(page.locator(".account-popover")).toHaveCount(0);
  await page.getByRole("link", { name: "课笺学习空间" }).click();
  await expect(page).toHaveURL(/\/dashboard$/);
});

test("the account menu opens from the keyboard and Escape returns focus", async ({ page }) => {
  const account = createAccountDouble();
  await account.attach(page);
  await signIn(page, "student@example.test");
  await page.waitForURL(/\/dashboard$/);

  const trigger = accountMenuTrigger(page, "示例学生");
  await trigger.focus();
  await page.keyboard.press("Enter");
  await expect(page.locator(".account-popover")).toBeVisible();

  await page.keyboard.press("Escape");
  await expect(page.locator(".account-popover")).toHaveCount(0);
  await expect(trigger).toBeFocused();
});

test("the account menu opens and closes by tap on a narrow screen", async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 844 });
  const account = createAccountDouble();
  await account.attach(page);
  await signIn(page, "student@example.test");
  await page.waitForURL(/\/dashboard$/);
  await page.goto("/");

  await accountMenuTrigger(page, "示例学生").tap();
  await expect(page.locator(".account-popover")).toBeVisible();

  // Tap empty page space outside the popover (the menu overlays the top of the page).
  await page.touchscreen.tap(20, 500);
  await expect(page.locator(".account-popover")).toHaveCount(0);
});

test("a pending account carries its review tag in the menu, not the main nav", async ({ page }) => {
  const account = createAccountDouble();
  await account.attach(page);
  await signIn(page, "pending@example.test");
  await expect(page).toHaveURL(/\/dashboard$/);

  const nav = page.getByRole("navigation", { name: "主导航" });
  await expect(nav.getByRole("link", { name: "审核状态" })).toHaveCount(0);

  const menu = await openAccountMenu(page, "示例待批教师");
  await expect(menu.getByText("教师资格审核中")).toBeVisible();
  await menu.getByRole("link", { name: "账号设置" }).click();
  await expect(page).toHaveURL(/\/account$/);

  await page.goto("/");
  await expect(page).toHaveURL(/\/dashboard$/);
  await expect(page.getByRole("link", { name: "查看审核状态" })).toHaveCount(0);
});

test("signing out from the account menu returns to the public entry", async ({ page }) => {
  const account = createAccountDouble();
  await account.attach(page);
  await signIn(page, "student@example.test");
  await page.waitForURL(/\/dashboard$/);

  await signOut(page, "示例学生");
  await expect(page).toHaveURL(/\/$/);
  await expect(page.getByRole("banner").getByRole("link", { name: "登录" })).toBeVisible();
  await expect(page.locator(".app-header")).not.toContainText("示例学生");
});
