import { mkdirSync } from "node:fs";
import { resolve } from "node:path";
import { expect, test } from "@playwright/test";
import { createCourseAuthoringDouble } from "./support/course-authoring-api.mjs";
import { createAccountDouble } from "./support/fake-account-api.mjs";

const outputDirectory = resolve("test-results", "course-screens");
const desktop = { width: 1280, height: 800 };
const narrow = { width: 390, height: 844 };

async function capture(page, name, viewport = desktop) {
  mkdirSync(outputDirectory, { recursive: true });
  await page.setViewportSize(viewport);
  await page.screenshot({
    path: resolve(outputDirectory, `${name}.png`),
    fullPage: true,
    animations: "disabled",
  });
}

async function signIn(page) {
  await page.goto("/login");
  await page.getByLabel("邮箱").fill("teacher@example.test");
  await page.getByLabel("密码").fill("mock-pass-1234");
  await page.getByRole("button", { name: "登录", exact: true }).click();
  await page.waitForURL(/\/dashboard$/);
}

test("captures teacher course authoring evidence", async ({ page }) => {
  const account = createAccountDouble();
  await account.attach(page);
  const courses = createCourseAuthoringDouble();
  await courses.attach(page);
  await signIn(page);

  await page.goto("/teacher");
  await expect(page.getByText("已上线课程", { exact: true })).toBeVisible();
  await capture(page, "01-teacher-workbench");

  await page
    .locator(".course-row", { hasText: "示例课程" })
    .getByRole("button", { name: "编辑课程" })
    .click();
  await expect(page.getByRole("heading", { name: "示例课程", level: 2 })).toBeVisible();
  await capture(page, "02-course-draft-metadata");

  await page.getByRole("tab", { name: "目录结构" }).click();
  await expect(page.getByRole("button", { name: "保存目录结构" })).toBeVisible();
  await capture(page, "03-course-toc-structure");

  await page.getByRole("tab", { name: "小节正文" }).click();
  await expect(page.getByLabel("Markdown 源码")).toBeVisible();
  await page.getByRole("button", { name: "预览" }).click();
  await expect(page.locator(".markdown-preview")).toBeVisible();
  await capture(page, "04-section-markdown-preview");

  await page.getByRole("tab", { name: "分类与标签" }).click();
  await expect(page.getByLabel("课程分类")).toBeVisible();
  await capture(page, "05-course-taxonomy");

  await page.getByRole("tab", { name: "审核与发布" }).click();
  await expect(page.getByLabel(/送审说明/)).toBeVisible();
  await capture(page, "06-course-review-submit");

  await page.getByRole("tab", { name: "课程信息" }).click();
  await capture(page, "07-course-draft-narrow", narrow);
});
