import { expect, test } from "@playwright/test";
import { createAccountDouble } from "./support/fake-account-api.mjs";

test("a sign-out in one tab re-verifies and clears the other tab", async ({ context }) => {
  const first = await context.newPage();
  const second = await context.newPage();
  const account = createAccountDouble();
  await account.attach(first);
  await account.attach(second);
  account.signInAs("student@example.test");

  await first.goto("/account");
  await second.goto("/account");
  await expect(first.getByRole("main").getByText("示例学生")).toBeVisible();
  await expect(second.getByRole("main").getByText("示例学生")).toBeVisible();

  await second.getByRole("button", { name: "退出登录" }).click();

  await expect(first).toHaveURL(/\/login\?redirect=%2Faccount$/);
  await expect(first.getByRole("heading", { name: "登录", level: 1 })).toBeVisible();
  await expect(first.getByRole("main")).not.toContainText("示例学生");
});

test("a late sign-out broadcast does not clear a newer identity", async ({ page }) => {
  const account = createAccountDouble();
  await account.attach(page);

  await page.goto("/login");
  await page.getByLabel("邮箱").fill("student@example.test");
  await page.getByLabel("密码").fill("mock-pass-1234");
  await page.getByRole("button", { name: "登录", exact: true }).click();
  await expect(page.getByRole("heading", { name: "我的空间" })).toBeVisible();
  const firstIssuedAt = account.state.issuedAt;

  await page.getByRole("button", { name: "退出登录" }).click();
  await expect(page.getByRole("heading", { name: "教学资料平台", level: 1 })).toBeVisible();

  await page.goto("/login");
  await page.getByLabel("邮箱").fill("student@example.test");
  await page.getByLabel("密码").fill("mock-pass-1234");
  await page.getByRole("button", { name: "登录", exact: true }).click();
  await expect(page.getByRole("heading", { name: "我的空间" })).toBeVisible();

  await page.evaluate((issuedAt) => {
    const channel = new BroadcastChannel("p2-identity");
    channel.postMessage({ type: "signed-out", issuedAt });
    channel.close();
  }, firstIssuedAt);

  await page.waitForTimeout(600);
  await expect(page).toHaveURL(/\/account$/);
  await expect(page.getByRole("heading", { name: "我的空间" })).toBeVisible();
  await expect(page.getByRole("main").getByText("示例学生")).toBeVisible();
});
