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

  await page.getByRole("button", { name: "插入资料" }).click();
  await expect(page.getByRole("dialog")).toContainText("课程讲义.pdf");
  await capture(page, "13-user-material-picker");
  for (const fileName of ["课程讲义.pdf", "练习数据.zip"]) {
    const dialog = page.getByRole("dialog");
    await dialog
      .locator(".picker-row", { hasText: fileName })
      .getByRole("button", { name: "选择" })
      .click();
    if (fileName !== "练习数据.zip") {
      await page.getByRole("button", { name: "插入资料" }).click();
    }
  }
  await page.getByRole("button", { name: "保存小节正文" }).click();
  await expect(page.getByText("小节正文已保存。")).toBeVisible();
  await page.getByRole("button", { name: "预览" }).click();
  await expect(page.locator(".markdown-material-image")).toBeVisible();
  await expect(page.locator("iframe.markdown-material-pdf")).toBeVisible();
  await expect(page.getByRole("link", { name: "下载资料" })).toBeVisible();
  await capture(page, "14-user-material-preview-mixed");
  await capture(page, "17-user-material-preview-narrow", narrow);

  await page.getByRole("button", { name: "插入资料" }).click();
  await page
    .getByRole("dialog")
    .locator(".picker-row", { hasText: "不可用图片.png" })
    .getByRole("button", { name: "选择" })
    .click();
  await page.getByRole("button", { name: "保存小节正文" }).click();
  await expect(page.getByText("小节正文已保存。")).toBeVisible();
  await expect(page.locator(".markdown-material-error")).toContainText("资料嵌入失败");
  await capture(page, "15-user-material-embed-failure");
  await capture(page, "20-user-material-embed-failure-narrow", narrow);

  await page.getByRole("tab", { name: "分类与标签" }).click();
  await expect(page.getByLabel("课程分类")).toBeVisible();
  await capture(page, "05-course-taxonomy");

  await page.getByRole("tab", { name: "审核与发布" }).click();
  await expect(page.getByLabel(/送审说明/)).toBeVisible();
  await capture(page, "06-course-review-submit");

  await page.getByRole("tab", { name: "课程信息" }).click();
  await capture(page, "07-course-draft-narrow", narrow);
});

test("captures teacher publication failure without retry permission", async ({ page }) => {
  const account = createAccountDouble();
  await account.attach(page);
  const courses = createCourseAuthoringDouble();
  courses.setPublicationFailed();
  await courses.attach(page);
  await signIn(page);
  await page.goto("/teacher");
  await page
    .locator(".course-row", { hasText: "已上线课程" })
    .getByRole("button", { name: "编辑课程" })
    .click();
  await expect(page.getByRole("heading", { name: "已上线课程", level: 2 })).toBeVisible();
  await page.getByRole("tab", { name: "审核与发布" }).click();
  await expect(page.getByText(/发布失败（INDEX_VERIFICATION_FAILED）/)).toBeVisible();
  await expect(page.getByRole("button", { name: "重试发布" })).toHaveCount(0);
  await capture(page, "16-user-publication-failed-no-retry");
});

test("captures section body conflict evidence", async ({ page }) => {
  const account = createAccountDouble();
  await account.attach(page);
  const courses = createCourseAuthoringDouble();
  await courses.attach(page);
  await signIn(page);
  await page.goto("/teacher");
  await page
    .locator(".course-row", { hasText: "示例课程" })
    .getByRole("button", { name: "编辑课程" })
    .click();
  await expect(page.getByRole("heading", { name: "示例课程", level: 2 })).toBeVisible();
  await page.getByRole("tab", { name: "小节正文" }).click();
  await expect(page.getByLabel("Markdown 源码")).toHaveValue(/欢迎/);

  courses.state.bodies.get(courses.sectionId).bodyMarkdown =
    '## 同事最新正文\n\n来自另一个编辑会话的内容。\n\n::material{ref="r1"}\n';
  courses.bumpRevision();
  await page.getByLabel("Markdown 源码").fill("## 我的本地未保存内容\n\n等待明确合并。");
  await page.getByRole("button", { name: "保存小节正文" }).click();
  await expect(page.getByText(/草稿已被其他编辑更新，保存已暂停/)).toBeVisible();
  await expect(page.locator('[aria-label="服务器最新正文"]')).toContainText("同事最新正文");
  await expect(page.getByRole("button", { name: "保存小节正文" })).toBeDisabled();
  await capture(page, "18-user-section-conflict");
  await capture(page, "19-user-section-conflict-narrow", narrow);
});
