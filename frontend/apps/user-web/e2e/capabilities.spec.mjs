import { expect, test } from "@playwright/test";
import { createAccountDouble } from "./support/fake-account-api.mjs";

async function signIn(page, email) {
  await page.goto("/login");
  await page.getByLabel("邮箱").fill(email);
  await page.getByLabel("密码").fill("mock-pass-1234");
  await page.getByRole("button", { name: "登录", exact: true }).click();
}

test("a student keeps student capability and is refused the teacher area", async ({ page }) => {
  const account = createAccountDouble();
  await account.attach(page);

  await signIn(page, "student@example.test");
  await expect(page).toHaveURL(/\/account$/);
  await expect(page.getByText("学生能力：可用")).toBeVisible();
  await expect(page.getByText("教师能力：不可用")).toBeVisible();

  await page.goto("/teacher");
  await expect(page).toHaveURL(/\/account$/);
});

test("a teacher inherits student access and may open the teacher area", async ({ page }) => {
  const account = createAccountDouble();
  await account.attach(page);

  await signIn(page, "teacher@example.test");
  await expect(page).toHaveURL(/\/account$/);
  await expect(page.getByText("学生能力：可用")).toBeVisible();
  await expect(page.getByText("教师能力：可用")).toBeVisible();

  await page.goto("/teacher");
  await expect(page.getByRole("heading", { name: "教师工作区", level: 1 })).toBeVisible();
});

test("a pending teacher only reaches the pending entry", async ({ page }) => {
  const account = createAccountDouble();
  await account.attach(page);

  await signIn(page, "pending@example.test");
  await expect(page).toHaveURL(/\/pending$/);
  await expect(page.getByRole("heading", { name: "教师资格待批", level: 1 })).toBeVisible();

  await page.goto("/account");
  await expect(page).toHaveURL(/\/pending$/);
  await page.goto("/teacher");
  await expect(page).toHaveURL(/\/pending$/);
});

test("an administrator inherits student and teacher access", async ({ page }) => {
  const account = createAccountDouble();
  await account.attach(page);

  await signIn(page, "admin@example.test");
  await expect(page).toHaveURL(/\/account$/);
  await page.goto("/teacher");
  await expect(page.getByRole("heading", { name: "教师工作区", level: 1 })).toBeVisible();
});

test("a guarded deep link is restored after sign-in only for a permitted target", async ({
  page,
}) => {
  const account = createAccountDouble();
  await account.attach(page);

  await page.goto("/teacher");
  await expect(page).toHaveURL(/\/login\?redirect=%2Fteacher$/);
  await page.getByLabel("邮箱").fill("teacher@example.test");
  await page.getByLabel("密码").fill("mock-pass-1234");
  await page.getByRole("button", { name: "登录", exact: true }).click();
  await expect(page).toHaveURL(/\/teacher$/);
});

test("sign-in does not restore an external redirect target", async ({ page }) => {
  const account = createAccountDouble();
  await account.attach(page);

  await page.goto("/login?redirect=https%3A%2F%2Fevil.example.test%2F");
  await page.getByLabel("邮箱").fill("student@example.test");
  await page.getByLabel("密码").fill("mock-pass-1234");
  await page.getByRole("button", { name: "登录", exact: true }).click();
  await expect(page).toHaveURL(/\/account$/);
});
