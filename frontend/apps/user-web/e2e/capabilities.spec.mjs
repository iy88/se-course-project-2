import { expect, test } from "@playwright/test";
import { createAccountDouble } from "./support/fake-account-api.mjs";
import { openAccountMenu } from "./support/session.mjs";

async function signIn(page, email) {
  await page.goto("/login");
  await page.getByLabel("邮箱").fill(email);
  await page.getByLabel("密码").fill("mock-pass-1234");
  await page.getByRole("button", { name: "登录", exact: true }).click();
}

const nav = (page) => page.getByRole("navigation", { name: "主导航" });

test("a student keeps the student entry and is refused the teacher area", async ({ page }) => {
  const account = createAccountDouble();
  await account.attach(page);

  await signIn(page, "student@example.test");
  await expect(page).toHaveURL(/\/dashboard$/);
  await expect(page.getByRole("heading", { name: "学习空间", level: 1 })).toBeVisible();
  await expect(nav(page).getByRole("link", { name: "教师工作区" })).toHaveCount(0);

  await page.goto("/");
  await expect(
    page.getByRole("main").getByRole("heading", { name: "学习空间", level: 1 }),
  ).toBeVisible();
  await expect(page.getByRole("main").getByRole("link", { name: "教师工作区" })).toHaveCount(0);

  await page.goto("/teacher");
  await expect(page).toHaveURL(/\/forbidden$/);
  await expect(page.getByRole("heading", { name: "当前账号无法访问此页面" })).toBeVisible();
});

test("a teacher inherits student access and may open the teacher area", async ({ page }) => {
  const account = createAccountDouble();
  await account.attach(page);

  await signIn(page, "teacher@example.test");
  await expect(page).toHaveURL(/\/dashboard$/);
  await expect(page.getByRole("heading", { name: "学习空间", level: 1 })).toBeVisible();
  await expect(nav(page).getByRole("link", { name: "教师工作区" })).toBeVisible();

  await page.goto("/");
  await expect(
    page.getByRole("main").getByRole("heading", { name: "学习空间", level: 1 }),
  ).toBeVisible();

  await page.goto("/account");
  await expect(page.getByText("已通过", { exact: true })).toBeVisible();
  await expect(page.getByRole("link", { name: "申请历史" })).toBeVisible();

  await page.goto("/teacher");
  await expect(page.getByRole("heading", { name: "教师工作区", level: 1 })).toBeVisible();
  await expect(page.getByText("暂无可管理的课程。")).toBeVisible();

  const workspaceTabs = page.getByRole("navigation", { name: "教师工作区" });
  await expect(workspaceTabs.getByRole("link", { name: "课程", exact: true })).toHaveAttribute(
    "aria-current",
    "page",
  );
  await workspaceTabs.getByRole("link", { name: "维护待办" }).click();
  await expect(page).toHaveURL(/\/teacher\/maintenance$/);
  await expect(page.getByRole("heading", { name: "课程维护", level: 1 })).toBeVisible();
  await expect(workspaceTabs.getByRole("link", { name: "维护待办" })).toHaveAttribute(
    "aria-current",
    "page",
  );
  await workspaceTabs.getByRole("link", { name: "课程", exact: true }).click();
  await expect(page).toHaveURL(/\/teacher$/);
  await expect(page.getByRole("heading", { name: "教师工作区", level: 1 })).toBeVisible();
});

test("a pending teacher reaches the dashboard but not the teacher area", async ({ page }) => {
  const account = createAccountDouble();
  await account.attach(page);

  await signIn(page, "pending@example.test");
  await expect(page).toHaveURL(/\/dashboard$/);
  await expect(page.getByRole("heading", { name: "学习空间", level: 1 })).toBeVisible();
  await expect(nav(page).getByRole("link", { name: "审核状态" })).toHaveCount(0);

  const menu = await openAccountMenu(page, "示例待批教师");
  await expect(menu.getByText("教师资格审核中")).toBeVisible();
  await expect(menu.getByRole("link", { name: "账号设置" })).toBeVisible();

  await page.goto("/");
  await expect(page).toHaveURL(/\/dashboard$/);
  await expect(page.getByRole("link", { name: "查看审核状态" })).toHaveCount(0);

  await page.goto("/dashboard");
  await expect(page).toHaveURL(/\/dashboard$/);
  await page.goto("/teacher-qualification-applications");
  await expect(page).toHaveURL(/\/teacher-qualification-applications$/);
  await page.goto("/account");
  await expect(page).toHaveURL(/\/account$/);
  await expect(page.getByRole("heading", { name: "教师资格", level: 2 })).toBeVisible();
  await expect(page.getByText("审核中", { exact: true })).toBeVisible();
  await page.goto("/teacher");
  await expect(page).toHaveURL(/\/forbidden$/);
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
  await expect(page).toHaveURL(/\/dashboard$/);
});

test("a refused redirect lands on forbidden after permission is checked", async ({ page }) => {
  const account = createAccountDouble();
  await account.attach(page);

  await page.goto("/teacher");
  await expect(page).toHaveURL(/\/login\?redirect=%2Fteacher$/);
  await page.getByLabel("邮箱").fill("student@example.test");
  await page.getByLabel("密码").fill("mock-pass-1234");
  await page.getByRole("button", { name: "登录", exact: true }).click();
  await expect(page).toHaveURL(/\/forbidden$/);
  await expect(page.getByRole("heading", { name: "当前账号无法访问此页面" })).toBeVisible();
  await expect(page.getByRole("link", { name: "返回" })).toBeVisible();
});
