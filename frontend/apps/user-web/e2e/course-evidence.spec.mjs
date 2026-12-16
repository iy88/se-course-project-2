import { mkdirSync } from "node:fs";
import { resolve } from "node:path";
import { expect, test } from "@playwright/test";
import { createCourseAuthoringDouble } from "./support/course-authoring-api.mjs";
import { createAccountDouble } from "./support/fake-account-api.mjs";

const outputDirectory = resolve("test-results", "course-screens");
const desktop = { width: 1280, height: 800 };
const narrow = { width: 390, height: 844 };

async function capture(page, name, viewport = desktop, fullPage = true) {
  mkdirSync(outputDirectory, { recursive: true });
  await page.setViewportSize(viewport);
  await page.screenshot({
    path: resolve(outputDirectory, `${name}.png`),
    fullPage,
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

async function openCourse(page, name) {
  await page
    .locator(".course-row", { hasText: name })
    .getByRole("button", { name: "编辑课程" })
    .click();
  await expect(page.getByRole("heading", { name, level: 2 })).toBeVisible();
}

async function openFirstSection(page) {
  await page.getByRole("link", { name: "小节正文" }).click();
  await expect(page).toHaveURL(/\/sections\/[0-9a-f-]+$/);
  await expect(page.getByRole("button", { name: "源码", exact: true })).toBeVisible();
  await page.getByRole("button", { name: "源码", exact: true }).click();
  await expect(page.getByLabel("Markdown 源码")).toBeVisible();
}

test("captures section WYSIWYG editing and material insertion on desktop and narrow", async ({
  page,
}) => {
  const account = createAccountDouble();
  await account.attach(page);
  const courses = createCourseAuthoringDouble();
  await courses.attach(page);
  await signIn(page);
  await page.goto(`/teacher/courses/${courses.courseIds.draft}/sections/${courses.sectionId}`);
  await expect(page.getByRole("button", { name: "所见即所得" })).toHaveAttribute(
    "aria-pressed",
    "true",
  );
  await expect(page.locator(".wysiwyg-editor")).toBeVisible();
  await capture(page, "26-user-section-wysiwyg");
  await capture(page, "27-user-section-wysiwyg-narrow", narrow);

  await page.setViewportSize(desktop);
  await page.getByRole("button", { name: "插入资料" }).click();
  const dialog = page.getByRole("dialog");
  await expect(dialog).toContainText("课程讲义.pdf");
  await dialog
    .locator(".picker-row", { hasText: "课程讲义.pdf" })
    .getByRole("button", { name: "选择" })
    .click();
  await expect(page.locator(".wysiwyg-editor .material-node")).toHaveCount(2);
  await capture(page, "28-user-section-wysiwyg-material");
  await capture(page, "29-user-section-wysiwyg-material-narrow", narrow);
});

test("captures section WYSIWYG fallback to source on desktop and narrow", async ({ page }) => {
  const account = createAccountDouble();
  await account.attach(page);
  const courses = createCourseAuthoringDouble();
  await courses.attach(page);
  courses.state.bodies.get(courses.sectionId).bodyMarkdown =
    '<script>alert(1)</script>\n\n[危险链接](javascript:alert(1))\n\n::material{ref="r1"}\n';
  await signIn(page);
  await page.goto(`/teacher/courses/${courses.courseIds.draft}/sections/${courses.sectionId}`);
  await expect(page.locator("#wysiwyg-unavailable-reason")).toContainText("原始 HTML");
  await expect(page.getByLabel("Markdown 源码")).toBeVisible();
  await capture(page, "30-user-section-wysiwyg-fallback");
  await capture(page, "31-user-section-wysiwyg-fallback-narrow", narrow);
});

test("captures teacher course authoring evidence", async ({ page }) => {
  const account = createAccountDouble();
  await account.attach(page);
  const courses = createCourseAuthoringDouble();
  await courses.attach(page);
  await signIn(page);

  await page.goto("/teacher");
  await expect(page.getByText("已上线课程", { exact: true })).toBeVisible();
  await capture(page, "01-teacher-workbench");

  await openCourse(page, "示例课程");
  await capture(page, "02-course-draft-metadata");

  await page.getByRole("tab", { name: "目录结构" }).click();
  await expect(page.getByRole("button", { name: "保存目录结构" })).toBeVisible();
  await capture(page, "03-course-toc-structure");

  await openFirstSection(page);
  await expect(page.getByRole("navigation", { name: "章节目录" })).toBeVisible();
  await capture(page, "21-user-section-workspace");
  await capture(page, "24-user-section-narrow", narrow);
  await page.setViewportSize(desktop);
  const source = page.getByLabel("Markdown 源码");
  const original = await source.inputValue();
  await source.fill(original + "补充课堂练习");
  await page.getByRole("link", { name: "第二节" }).click();
  const guard = page.getByRole("dialog", { name: "存在未保存的修改" });
  await expect(guard).toBeVisible();
  await capture(page, "25-user-section-unsaved", desktop, false);
  await guard.getByRole("button", { name: "取消" }).click();
  await source.fill(original);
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

  await page.getByRole("button", { name: "打开章节目录" }).click();
  const drawer = page.getByRole("dialog", { name: "章节目录" });
  await expect(drawer).toBeVisible();
  await capture(page, "22-user-section-drawer-narrow", narrow, false);
  await drawer.getByRole("button", { name: "关闭章节目录" }).click();
  await page.setViewportSize(desktop);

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

  await page.setViewportSize(desktop);
  await page.getByRole("link", { name: "课程设置" }).click();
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
  await openCourse(page, "已上线课程");
  await page.getByRole("tab", { name: "审核与发布" }).click();
  await expect(
    page.getByText("课程发布失败。课程搜索索引未通过核验。请联系管理员处理。"),
  ).toBeVisible();
  const bodyText = await page.locator("body").innerText();
  expect(bodyText).not.toContain("INDEX_VERIFICATION_FAILED");
  await expect(page.getByRole("button", { name: "重试发布" })).toHaveCount(0);
  await capture(page, "16-user-publication-failed-no-retry");
  await page
    .getByRole("alert")
    .screenshot({ path: resolve(outputDirectory, "user-failure-reason.png") });
});

test("captures teacher unknown publication failure without code leakage", async ({ page }) => {
  const account = createAccountDouble();
  await account.attach(page);
  const courses = createCourseAuthoringDouble();
  courses.setPublicationFailed("UNKNOWN_INDEX_FAILURE");
  await courses.attach(page);
  await signIn(page);
  await page.goto("/teacher");
  await openCourse(page, "已上线课程");
  await page.getByRole("tab", { name: "审核与发布" }).click();
  await expect(
    page.getByText("课程发布失败。暂时无法确定具体原因。请联系管理员处理。"),
  ).toBeVisible();
  const bodyText = await page.locator("body").innerText();
  expect(bodyText).not.toContain("UNKNOWN_INDEX_FAILURE");
  await expect(page.getByRole("button", { name: "重试发布" })).toHaveCount(0);
  await capture(page, "23-user-publication-failed-unknown");
});

test("captures teacher invalidated publication candidate without retry", async ({ page }) => {
  const account = createAccountDouble();
  await account.attach(page);
  const courses = createCourseAuthoringDouble();
  courses.setPublicationInvalidated("BINDING_MATERIAL_NOT_AVAILABLE");
  await courses.attach(page);
  await signIn(page);
  await page.goto("/teacher");
  await openCourse(page, "已上线课程");
  await page.getByRole("tab", { name: "审核与发布" }).click();
  await expect(
    page.getByText("发布候选已失效，请修改草稿后重新送审。绑定的资料当前不可用。"),
  ).toBeVisible();
  expect(await page.locator("body").innerText()).not.toContain("BINDING_MATERIAL_NOT_AVAILABLE");
  await expect(page.getByRole("button", { name: "重试发布" })).toHaveCount(0);
  await capture(page, "32-user-publication-invalidated");
});

test("captures section body conflict evidence", async ({ page }) => {
  const account = createAccountDouble();
  await account.attach(page);
  const courses = createCourseAuthoringDouble();
  await courses.attach(page);
  await signIn(page);
  await page.goto("/teacher");
  await openCourse(page, "示例课程");
  await openFirstSection(page);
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
