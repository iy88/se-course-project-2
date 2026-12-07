import { mkdirSync } from "node:fs";
import { resolve } from "node:path";
import { test } from "@playwright/test";
import { createAccountDouble } from "./support/fake-account-api.mjs";

// Review evidence only: the PNG files stay in the git-ignored test-results directory.
const outputDirectory = resolve("test-results", "screens");

async function capture(page, name) {
  mkdirSync(outputDirectory, { recursive: true });
  await page.setViewportSize({ width: 1280, height: 800 });
  // Let the router settle so the active navigation item is painted in the screenshot.
  await page.waitForTimeout(200);
  await page.screenshot({ path: resolve(outputDirectory, `${name}.png`), fullPage: true });
}

async function signIn(page, email) {
  await page.goto("/login");
  await page.getByLabel("邮箱").fill(email);
  await page.getByLabel("密码").fill("mock-pass-1234");
  await page.getByRole("button", { name: "登录", exact: true }).click();
}

test("captures the entry, sign-in and account states", async ({ page }) => {
  const account = createAccountDouble();
  await account.attach(page);

  await page.goto("/");
  await capture(page, "01-public-entry");

  await page.goto("/login");
  await capture(page, "02-sign-in-form");

  await page.getByLabel("邮箱").fill("student@example.test");
  await page.getByLabel("密码").fill("wrong-password-1");
  await page.getByRole("button", { name: "登录", exact: true }).click();
  await page.waitForSelector("[role=alert]");
  await capture(page, "03-invalid-credentials");

  await page.getByLabel("密码").fill("mock-pass-1234");
  await page.getByRole("button", { name: "登录", exact: true }).click();
  await page.waitForURL(/\/account$/);
  await capture(page, "04-account-student");

  await page.getByRole("button", { name: "退出登录" }).click();
  await page.waitForURL(/\/$/);
  await capture(page, "05-after-sign-out");
});

test("captures the refused and unavailable states", async ({ page }) => {
  const account = createAccountDouble();
  await account.attach(page);

  await page.goto("/login");
  await page.getByLabel("邮箱").fill("disabled@example.test");
  await page.getByLabel("密码").fill("mock-pass-1234");
  await page.getByRole("button", { name: "登录", exact: true }).click();
  await page.waitForSelector("[role=alert]");
  await capture(page, "06-account-disabled");

  account.fail({
    signIn: {
      status: 429,
      code: "ACCOUNT_ENTRY_RATE_LIMITED",
      message: "尝试次数过多。",
      retryAfterSeconds: 7,
    },
  });
  await page.getByLabel("邮箱").fill("student@example.test");
  await page.getByRole("button", { name: "登录", exact: true }).click();
  await page.waitForSelector("text=请 7 秒后再试。");
  await capture(page, "07-rate-limited");
});

test("captures the guarded pages and the unavailable identity check", async ({ page }) => {
  const account = createAccountDouble();
  await account.attach(page);

  account.signInAs("teacher@example.test");
  await signIn(page, "teacher@example.test");
  await page.waitForURL(/\/account$/);
  await capture(page, "08-account-teacher");

  await page.goto("/teacher");
  await page.waitForSelector("h1");
  await capture(page, "09-teacher-workspace");

  await page.context().clearCookies();
  account.signInAs("pending@example.test");
  await page.goto("/pending");
  await page.waitForSelector("h1");
  await capture(page, "10-pending-entry");

  account.signInAs("student@example.test");
  account.fail({
    session: { status: 503, code: "AUTHENTICATION_UNAVAILABLE", message: "身份服务暂不可用。" },
  });
  await page.goto("/account");
  await page.waitForSelector("text=无法确认登录状态");
  await capture(page, "11-identity-unavailable");
});
