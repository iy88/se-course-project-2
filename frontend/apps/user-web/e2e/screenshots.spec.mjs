import { mkdirSync, rmSync } from "node:fs";
import { resolve } from "node:path";
import { expect, test } from "@playwright/test";
import { createAccountDouble } from "./support/fake-account-api.mjs";

// Review evidence only: the PNG files stay in the git-ignored test-results directory.
const outputDirectory = resolve("test-results", "screens");
const desktop = { width: 1280, height: 800 };
const narrow = { width: 390, height: 844 };

async function capture(page, name, viewport = desktop) {
  mkdirSync(outputDirectory, { recursive: true });
  await page.setViewportSize(viewport);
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

test.beforeAll(() => {
  rmSync(outputDirectory, { recursive: true, force: true });
});

test("captures the public entry and the sign-in states", async ({ page }) => {
  const account = createAccountDouble();
  await account.attach(page);

  await page.goto("/");
  await capture(page, "01-home-anonymous");
  await capture(page, "02-home-anonymous-narrow", narrow);

  await page.goto("/login");
  await capture(page, "03-sign-in");
  await capture(page, "04-sign-in-narrow", narrow);

  await page.setViewportSize(desktop);
  await page.getByLabel("邮箱").fill("student@example.test");
  await page.getByLabel("密码").fill("wrong-password-1");
  await page.getByRole("button", { name: "登录", exact: true }).click();
  await page.waitForSelector("[role=alert]");
  await capture(page, "05-sign-in-invalid-credentials");

  await page.getByLabel("邮箱").fill("disabled@example.test");
  await page.getByLabel("密码").fill("mock-pass-1234");
  await page.getByRole("button", { name: "登录", exact: true }).click();
  await page.getByText("该账号已停用，无法登录。").waitFor();
  await capture(page, "06-sign-in-disabled");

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
  await capture(page, "07-sign-in-rate-limited");
});

test("captures the signed-in home and the student account panel", async ({ page }) => {
  const account = createAccountDouble();
  await account.attach(page);
  await signIn(page, "student@example.test");
  await page.waitForURL(/\/account$/);

  await page.goto("/");
  await page.getByRole("main").getByRole("link", { name: "进入我的空间" }).waitFor();
  await capture(page, "08-home-signed-in");

  await page.goto("/account");
  await page.waitForSelector("h1");
  await capture(page, "09-account-student");
});

test("captures the teacher, pending and re-check failure states", async ({ context, page }) => {
  const account = createAccountDouble();
  await account.attach(page);
  await signIn(page, "teacher@example.test");
  await page.waitForURL(/\/account$/);

  await page.goto("/");
  await page.getByRole("main").getByRole("link", { name: "教师工作区" }).waitFor();
  await capture(page, "10-home-teacher");

  await page.goto("/account");
  await page.waitForSelector("h1");
  await capture(page, "11-account-teacher");

  await page.goto("/teacher");
  await page.getByText("暂无可管理的课程。").waitFor();
  await capture(page, "12-teacher-workspace");

  account.signInAs("pending@example.test");
  await page.goto("/pending");
  await expect(page.getByRole("heading", { name: "教师资格审核中" })).toBeVisible();
  await capture(page, "13-pending-entry");

  // A second tab triggers a re-check after protected content is already on screen.
  account.signInAs("student@example.test");
  await page.goto("/account");
  await page.getByRole("main").getByText("示例学生").waitFor();
  const other = await context.newPage();
  await account.attach(other);
  await other.goto("/");
  account.fail({
    session: { status: 503, code: "AUTHENTICATION_UNAVAILABLE", message: "身份服务暂不可用。" },
  });
  await other.evaluate(() => {
    const channel = new BroadcastChannel("p2-identity");
    channel.postMessage({ type: "signed-in", issuedAt: new Date().toISOString() });
    channel.close();
  });
  await page.getByRole("heading", { name: "无法确认登录状态" }).waitFor();
  await expect(page.getByRole("main")).not.toContainText("示例学生");
  await capture(page, "14-identity-unavailable");
  await other.close();
});
