import { expect } from "@playwright/test";

export async function signIn(page, email = "teacher@example.test") {
  await page.goto("/login");
  await page.getByLabel("邮箱").fill(email);
  await page.getByLabel("密码").fill("mock-pass-1234");
  await page.getByRole("button", { name: "登录", exact: true }).click();
  await page.waitForURL(/\/dashboard$/);
}

export async function showSource(page) {
  const sourceButton = page.getByRole("button", { name: "源码", exact: true });
  await expect(sourceButton).toBeVisible();
  await sourceButton.click();
  await expect(page.getByLabel("Markdown 源码")).toBeVisible();
}

export async function chooseMaterial(page, fileName) {
  await page.getByRole("button", { name: "插入资料" }).click();
  const dialog = page.getByRole("dialog");
  await expect(dialog).toBeVisible();
  await dialog
    .locator(".picker-row", { hasText: fileName })
    .getByRole("button", { name: "选择" })
    .click();
}
