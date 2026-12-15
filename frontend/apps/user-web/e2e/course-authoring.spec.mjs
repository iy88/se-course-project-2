import { expect, test } from "@playwright/test";
import { createCourseAuthoringDouble } from "./support/course-authoring-api.mjs";
import { createAccountDouble } from "./support/fake-account-api.mjs";

async function signIn(page, email) {
  await page.goto("/login");
  await page.getByLabel("邮箱").fill(email);
  await page.getByLabel("密码").fill("mock-pass-1234");
  await page.getByRole("button", { name: "登录", exact: true }).click();
  await page.waitForURL(/\/dashboard$/);
}

async function openCourse(page, name) {
  await page.goto("/teacher");
  await expect(page.getByRole("heading", { name: "教师工作区", level: 1 })).toBeVisible();
  await page
    .locator(".course-row", { hasText: name })
    .getByRole("button", { name: "编辑课程" })
    .click();
  await expect(page.getByRole("heading", { name, level: 2 })).toBeVisible();
}

async function chooseMaterial(page, fileName) {
  await page.getByRole("button", { name: "插入资料" }).click();
  const dialog = page.getByRole("dialog");
  await expect(dialog).toBeVisible();
  await dialog
    .locator(".picker-row", { hasText: fileName })
    .getByRole("button", { name: "选择" })
    .click();
}

test("列表、创建课程与草稿各编辑区可用", async ({ page }) => {
  const account = createAccountDouble();
  await account.attach(page);
  const courses = createCourseAuthoringDouble();
  await courses.attach(page);
  await signIn(page, "teacher@example.test");

  await page.goto("/teacher");
  await expect(page.getByText("示例课程", { exact: true })).toBeVisible();
  await expect(page.getByText("已上线课程", { exact: true })).toBeVisible();

  // Create a course and enter its draft editor.
  await page.getByRole("button", { name: "创建课程" }).click();
  await page.getByLabel("课程名称", { exact: true }).fill("全新课程");
  await page.locator("form").getByRole("button", { name: "创建课程" }).click();
  await expect(page.getByRole("heading", { name: "全新课程", level: 2 })).toBeVisible();
  await expect(page.getByText(/草稿版本 1/)).toBeVisible();
  await page.getByRole("button", { name: "返回课程列表" }).click();

  await openCourse(page, "示例课程");

  // Metadata with draftRevision.
  await page.getByLabel("课程名称", { exact: true }).fill("示例课程（修订）");
  await page.getByRole("button", { name: "保存课程信息" }).click();
  await expect(page.getByText("课程信息已保存。")).toBeVisible();
  await expect(page.getByText(/草稿版本 4/)).toBeVisible();
  await expect(page.getByRole("heading", { name: "示例课程（修订）", level: 2 })).toBeVisible();

  // TOC add/edit/reorder/delete and save.
  await page.getByRole("tab", { name: "目录结构" }).click();
  await page.getByRole("button", { name: "添加小节" }).click();
  await page.getByLabel("小节 1.3").fill("第三节");
  await page.getByRole("button", { name: "保存目录结构" }).click();
  await expect(page.getByText("目录结构已保存。")).toBeVisible();
  await expect(page.getByLabel("小节 1.3")).toHaveValue("第三节");

  // Section Markdown source + safe preview + reference marker.
  await page.getByRole("tab", { name: "小节正文" }).click();
  const markdown = page.getByLabel("Markdown 源码");
  await expect(markdown).toHaveValue(/欢迎/);
  await page
    .getByLabel("Markdown 源码")
    .fill('## 欢迎\n\n<script>alert(1)</script>\n\n- 条目一\n\n::material{ref="r1"}\n');
  await page.getByRole("button", { name: "预览" }).click();
  await expect(page.locator(".markdown-preview")).toContainText("<script>alert(1)</script>");
  await expect(page.locator(".markdown-preview script")).toHaveCount(0);
  await expect(page.locator(".markdown-material-card")).toContainText("图片");
  await page.getByRole("button", { name: "保存小节正文" }).click();
  await expect(page.getByText("小节正文已保存。")).toBeVisible();

  // Taxonomy selection + new tag + rename proposal.
  await page.getByRole("tab", { name: "分类与标签" }).click();
  await page.getByLabel("课程分类").selectOption({ label: "计算机基础" });
  await page.getByLabel("分类「计算机基础」改名提案").fill("计算机科学");
  await page.getByRole("checkbox", { name: /算法/ }).check();
  await page.getByLabel("新建标签提案").fill("新主题");
  await page.getByRole("button", { name: "添加新标签" }).click();
  await page.getByRole("button", { name: "保存分类与标签" }).click();
  await expect(page.getByText("分类与标签已保存。")).toBeVisible();

  // Submit and withdraw review.
  await page.getByRole("tab", { name: "审核与发布" }).click();
  await page.getByLabel(/送审说明/).fill("请审核");
  await page.getByRole("button", { name: "提交首次上线审核" }).click();
  await expect(page.getByText("审核申请已提交。")).toBeVisible();
  await expect(page.getByText(/待审核申请：首次上线/)).toBeVisible();
  await page.getByRole("button", { name: "撤回申请" }).click();
  await expect(page.getByText(/申请已撤回/)).toBeVisible();
});

test("陈旧 draftRevision 冲突保留未保存内容并刷新版本", async ({ page }) => {
  const account = createAccountDouble();
  await account.attach(page);
  const courses = createCourseAuthoringDouble();
  await courses.attach(page);
  await signIn(page, "teacher@example.test");
  await openCourse(page, "示例课程");

  await page.getByLabel("课程名称", { exact: true }).fill("本地未保存名称");
  courses.bumpRevision();
  await page.getByRole("button", { name: "保存课程信息" }).click();
  await expect(page.getByText(/草稿已被其他编辑更新/)).toBeVisible();
  await expect(page.getByLabel("课程名称", { exact: true })).toHaveValue("本地未保存名称");
  await expect(page.getByText(/草稿版本 4/)).toBeVisible();

  await page.getByRole("button", { name: "保存课程信息" }).click();
  await expect(page.getByText("课程信息已保存。")).toBeVisible();
  await expect(page.getByRole("heading", { name: "本地未保存名称", level: 2 })).toBeVisible();
});

test("已上线课程可提交并撤回下线申请", async ({ page }) => {
  const account = createAccountDouble();
  await account.attach(page);
  const courses = createCourseAuthoringDouble();
  await courses.attach(page);
  await signIn(page, "teacher@example.test");
  await openCourse(page, "已上线课程");

  await page.getByRole("tab", { name: "审核与发布" }).click();
  await page.getByLabel("下线原因").fill("内容过时");
  await page.getByRole("button", { name: "提交下线申请" }).click();
  await expect(page.getByText("下线申请已提交。")).toBeVisible();
  await expect(page.getByText(/待审核下线申请/)).toBeVisible();
  await page.getByRole("button", { name: "撤回下线申请" }).click();
  await expect(page.getByText(/申请已撤回/)).toBeVisible();
});

test("两个编辑会话冲突后展示最新正文并要求明确合并", async ({ page }) => {
  const account = createAccountDouble();
  await account.attach(page);
  const courses = createCourseAuthoringDouble();
  await courses.attach(page);
  await signIn(page, "teacher@example.test");
  await openCourse(page, "示例课程");
  await page.getByRole("tab", { name: "小节正文" }).click();
  await expect(page.getByLabel("Markdown 源码")).toHaveValue(/欢迎/);

  const secondPage = await page.context().newPage();
  await account.attach(secondPage);
  await courses.attach(secondPage);
  await openCourse(secondPage, "示例课程");
  await secondPage.getByRole("tab", { name: "小节正文" }).click();
  await expect(secondPage.getByLabel("Markdown 源码")).toHaveValue(/欢迎/);

  await page.getByLabel("Markdown 源码").fill('## 会话 A\n\n::material{ref="r1"}\n');
  await page.getByRole("button", { name: "保存小节正文" }).click();
  await expect(page.getByText("小节正文已保存。")).toBeVisible();

  await secondPage.getByLabel("Markdown 源码").fill("## 会话 B 本地内容\n\n尚未合并的本地修改。");
  const secondSave = secondPage.getByRole("button", { name: "保存小节正文" });
  await secondSave.click();
  await expect(secondPage.getByText(/草稿已被其他编辑更新，保存已暂停/)).toBeVisible();
  const latestPanel = secondPage.locator('[aria-label="服务器最新正文"]');
  await expect(latestPanel).toContainText("会话 A");
  await expect(secondSave).toBeDisabled();
  expect(courses.state.bodies.get(courses.sectionId).bodyMarkdown).toContain("会话 A");
  expect(courses.state.bodies.get(courses.sectionId).bodyMarkdown).not.toContain("会话 B");

  await secondPage.getByRole("button", { name: "保留我的内容并基于最新版本合并" }).click();
  await expect(secondPage.getByText(/已载入最新正文版本/)).toBeVisible();
  await expect(secondSave).toBeEnabled();
  await secondSave.click();
  await expect(secondPage.getByText("小节正文已保存。")).toBeVisible();
  expect(courses.state.bodies.get(courses.sectionId).bodyMarkdown).toContain("会话 B 本地内容");
});

test("冲突后可放弃本地内容并加载最新正文", async ({ page }) => {
  const account = createAccountDouble();
  await account.attach(page);
  const courses = createCourseAuthoringDouble();
  await courses.attach(page);
  await signIn(page, "teacher@example.test");
  await openCourse(page, "示例课程");
  await page.getByRole("tab", { name: "小节正文" }).click();
  await expect(page.getByLabel("Markdown 源码")).toHaveValue(/欢迎/);
  courses.bumpRevision();
  await page.getByLabel("Markdown 源码").fill("本地内容不应覆盖");
  await page.getByRole("button", { name: "保存小节正文" }).click();
  await expect(page.getByText(/草稿已被其他编辑更新，保存已暂停/)).toBeVisible();
  await expect(page.getByRole("button", { name: "保存小节正文" })).toBeDisabled();
  await page.getByRole("button", { name: "放弃本地修改并加载最新正文" }).click();
  await expect(page.getByLabel("Markdown 源码")).toHaveValue(/欢迎/);
  await expect(page.getByRole("button", { name: "保存小节正文" })).toBeEnabled();
});

test("空草稿可绑定资料、插入引用并预览图片/PDF/下载", async ({ page }) => {
  const account = createAccountDouble();
  await account.attach(page);
  const courses = createCourseAuthoringDouble();
  await courses.attach(page);
  await signIn(page, "teacher@example.test");
  await page.goto("/teacher");
  await page.getByRole("button", { name: "创建课程" }).click();
  await page.getByLabel("课程名称", { exact: true }).fill("空草稿课程");
  await page.locator("form").getByRole("button", { name: "创建课程" }).click();
  await expect(page.getByRole("heading", { name: "空草稿课程", level: 2 })).toBeVisible();

  await page.getByRole("tab", { name: "资料绑定" }).click();
  await page.getByRole("button", { name: "添加资料" }).click();
  const dialog = page.getByRole("dialog");
  await expect(dialog).toContainText("示意图.png");
  await dialog
    .locator(".picker-row", { hasText: "示意图.png" })
    .getByRole("button", { name: "选择" })
    .click();
  await expect(page.getByText("已绑定资料：示意图.png。")).toBeVisible();
  await expect(page.locator(".binding-list")).toContainText("示意图.png");

  await page.getByRole("tab", { name: "目录结构" }).click();
  await page.getByRole("button", { name: "添加章节" }).click();
  await page.getByRole("button", { name: "添加小节" }).click();
  await page.getByLabel("小节 1.1").fill("新小节");
  await page.getByRole("button", { name: "保存目录结构" }).click();
  await expect(page.getByText("目录结构已保存。")).toBeVisible();

  await page.getByRole("tab", { name: "小节正文" }).click();
  await expect(page.getByLabel("Markdown 源码")).toHaveValue("");
  await chooseMaterial(page, "示意图.png");
  await expect(page.getByText("已绑定资料并插入引用，请保存小节正文。")).toBeVisible();
  await chooseMaterial(page, "课程讲义.pdf");
  await chooseMaterial(page, "练习数据.zip");
  await page.getByRole("button", { name: "保存小节正文" }).click();
  await expect(page.getByText("小节正文已保存。")).toBeVisible();
  await page.getByRole("button", { name: "预览" }).click();
  await expect(page.locator(".markdown-material-image")).toBeVisible();
  await expect(page.locator("iframe.markdown-material-pdf")).toBeVisible();
  await expect(page.getByRole("link", { name: "下载资料" })).toBeVisible();
  await expect(page.locator(".markdown-material-card")).toHaveCount(3);
});

test("资料嵌入失败与受限资料提示", async ({ page }) => {
  const account = createAccountDouble();
  await account.attach(page);
  const courses = createCourseAuthoringDouble();
  await courses.attach(page);
  await signIn(page, "teacher@example.test");
  await openCourse(page, "示例课程");
  await page.getByRole("tab", { name: "小节正文" }).click();
  await chooseMaterial(page, "不可用图片.png");
  await expect(page.getByText("已绑定资料并插入引用，请保存小节正文。")).toBeVisible();
  await page.getByRole("button", { name: "保存小节正文" }).click();
  await expect(page.getByText("小节正文已保存。")).toBeVisible();
  await page.getByRole("button", { name: "预览" }).click();
  await expect(page.locator(".markdown-material-error")).toContainText("资料嵌入失败");

  await page.getByRole("button", { name: "插入资料" }).click();
  const dialog = page.getByRole("dialog");
  await dialog
    .locator(".picker-row", { hasText: "受限资料.pdf" })
    .getByRole("button", { name: "选择" })
    .click();
  await expect(page.getByText("资料已限制关联，不能新增绑定。")).toBeVisible();
});

test("教师端只显示发布失败状态且没有重试入口", async ({ page }) => {
  const account = createAccountDouble();
  await account.attach(page);
  const courses = createCourseAuthoringDouble();
  courses.setPublicationFailed();
  await courses.attach(page);
  await signIn(page, "teacher@example.test");
  await openCourse(page, "已上线课程");
  await page.getByRole("tab", { name: "审核与发布" }).click();
  await expect(page.getByText(/发布失败（INDEX_VERIFICATION_FAILED）/)).toBeVisible();
  await expect(page.getByRole("button", { name: "重试发布" })).toHaveCount(0);
});
