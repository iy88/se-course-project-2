import { expect, test } from "@playwright/test";
import { createCourseAuthoringDouble } from "./support/course-authoring-api.mjs";
import { createAccountDouble } from "./support/fake-account-api.mjs";

async function signIn(page, email = "teacher@example.test") {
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
  await expect(page).toHaveURL(/\/teacher\/courses\/[0-9a-f-]+$/);
  await expect(page.getByRole("heading", { name, level: 2 })).toBeVisible();
}

async function openSectionWorkspace(page) {
  await page.getByRole("link", { name: "小节正文" }).click();
  await expect(page).toHaveURL(/\/sections\/[0-9a-f-]+$/);
  await showSource(page);
}

async function showSource(page) {
  const sourceButton = page.getByRole("button", { name: "源码", exact: true });
  await expect(sourceButton).toBeVisible();
  await sourceButton.click();
  await expect(page.getByLabel("Markdown 源码")).toBeVisible();
}

function courseTree(page) {
  return page.getByRole("navigation", { name: "章节目录" });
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
  await signIn(page);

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

  // Section Markdown source + safe preview + reference marker in its own route.
  await openSectionWorkspace(page);
  const markdown = page.getByLabel("Markdown 源码");
  await expect(markdown).toHaveValue(/欢迎/);
  await markdown.fill('## 欢迎\n\n<script>alert(1)</script>\n\n- 条目一\n\n::material{ref="r1"}\n');
  await page.getByRole("button", { name: "预览" }).click();
  await expect(page.locator(".markdown-preview")).toContainText("<script>alert(1)</script>");
  await expect(page.locator(".markdown-preview script")).toHaveCount(0);
  await expect(page.locator(".markdown-material-card")).toContainText("图片");
  await page.getByRole("button", { name: "保存小节正文" }).click();
  await expect(page.getByText("小节正文已保存。")).toBeVisible();

  await page.getByRole("link", { name: "课程设置" }).click();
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

test("节编辑子路由支持双栏、深链刷新和前进后退", async ({ page }) => {
  const account = createAccountDouble();
  await account.attach(page);
  const courses = createCourseAuthoringDouble();
  await courses.attach(page);
  await signIn(page);
  const courseId = courses.courseIds.draft;
  const first = courses.sectionId;
  const second = courses.sectionTwoId;
  const target = `/teacher/courses/${courseId}/sections/${first}`;

  await page.goto(target);
  await expect(page.getByRole("heading", { name: "教师工作区", level: 1 })).toBeVisible();
  await showSource(page);
  const tree = courseTree(page);
  await expect(tree).toBeVisible();
  await expect(tree.getByRole("link", { name: "第一节" })).toHaveAttribute("aria-current", "page");
  await expect(page.getByLabel("Markdown 源码")).toHaveValue(/欢迎/);
  await expect(page.locator(".section-editor-pane")).toBeVisible();
  const treeBox = await page.locator(".section-tree-sidebar").boundingBox();
  const editorBox = await page.locator(".section-editor-pane").boundingBox();
  expect(treeBox).not.toBeNull();
  expect(editorBox).not.toBeNull();
  expect(treeBox.x).toBeLessThan(editorBox.x);

  await tree.getByRole("link", { name: "第二节" }).click();
  await expect(page).toHaveURL(new RegExp(`/teacher/courses/${courseId}/sections/${second}$`));
  await showSource(page);
  await expect(courseTree(page).getByRole("link", { name: "第二节" })).toHaveAttribute(
    "aria-current",
    "page",
  );
  await expect(page.getByLabel("Markdown 源码")).toHaveValue("");

  await page.goBack();
  await expect(page).toHaveURL(new RegExp(`/sections/${first}$`));
  await showSource(page);
  await expect(courseTree(page).getByRole("link", { name: "第一节" })).toHaveAttribute(
    "aria-current",
    "page",
  );
  await expect(page.getByLabel("Markdown 源码")).toHaveValue(/欢迎/);

  await page.goForward();
  await expect(page).toHaveURL(new RegExp(`/sections/${second}$`));
  await page.reload();
  await showSource(page);
  await expect(courseTree(page).getByRole("link", { name: "第二节" })).toHaveAttribute(
    "aria-current",
    "page",
  );
  await expect(page.getByLabel("Markdown 源码")).toHaveValue("");
});

test("节编辑窄屏使用可关闭抽屉且无横向溢出", async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 844 });
  const account = createAccountDouble();
  await account.attach(page);
  const courses = createCourseAuthoringDouble();
  await courses.attach(page);
  await signIn(page);
  const courseId = courses.courseIds.draft;
  const first = courses.sectionId;
  const second = courses.sectionTwoId;
  await page.goto(`/teacher/courses/${courseId}/sections/${first}`);
  await expect(page.getByRole("button", { name: "所见即所得" })).toHaveAttribute(
    "aria-pressed",
    "true",
  );
  expect(
    await page.evaluate(
      () => document.documentElement.scrollWidth <= document.documentElement.clientWidth,
    ),
  ).toBe(true);
  await showSource(page);
  await expect(page.getByLabel("Markdown 源码")).toHaveValue(/欢迎/);

  const toggle = page.getByRole("button", { name: "打开章节目录" });
  await expect(toggle).toBeVisible();
  const noOverflow = async () =>
    page.evaluate(
      () => document.documentElement.scrollWidth <= document.documentElement.clientWidth,
    );
  expect(await noOverflow()).toBe(true);

  await toggle.click();
  const drawer = page.getByRole("dialog", { name: "章节目录" });
  await expect(drawer).toBeVisible();
  await expect(drawer.getByRole("link", { name: "第一节" })).toHaveAttribute(
    "aria-current",
    "page",
  );
  await drawer.getByRole("button", { name: "关闭章节目录" }).click();
  await expect(drawer).toHaveCount(0);

  await toggle.click();
  await page.keyboard.press("Escape");
  await expect(drawer).toHaveCount(0);

  await toggle.click();
  await drawer.getByRole("link", { name: "第二节" }).click();
  await expect(page).toHaveURL(new RegExp(`/sections/${second}$`));
  await expect(drawer).toHaveCount(0);
  await showSource(page);
  await expect(page.getByLabel("Markdown 源码")).toHaveValue("");
  expect(await noOverflow()).toBe(true);
});

test("未保存的正文和引用在切节与离开时确认", async ({ page }) => {
  const account = createAccountDouble();
  await account.attach(page);
  const courses = createCourseAuthoringDouble();
  await courses.attach(page);
  await signIn(page);
  const courseId = courses.courseIds.draft;
  const first = courses.sectionId;
  const second = courses.sectionTwoId;
  await page.goto(`/teacher/courses/${courseId}/sections/${first}`);
  await showSource(page);
  const source = page.getByLabel("Markdown 源码");
  await expect(source).toHaveValue(/欢迎/);
  const dirtyBody = '## 未保存正文\n\n::material{ref="r1"}\n';
  await source.fill(dirtyBody);

  const dialog = page.getByRole("dialog", { name: "存在未保存的修改" });
  await courseTree(page).getByRole("link", { name: "第二节" }).click();
  await expect(dialog).toBeVisible();
  await dialog.getByRole("button", { name: "取消" }).click();
  await expect(dialog).toHaveCount(0);
  await expect(page).toHaveURL(new RegExp(`/sections/${first}$`));
  await expect(source).toHaveValue(dirtyBody);

  await courseTree(page).getByRole("link", { name: "第二节" }).click();
  await expect(dialog).toBeVisible();
  await dialog.getByRole("button", { name: "确认离开" }).click();
  await expect(page).toHaveURL(new RegExp(`/sections/${second}$`));
  await showSource(page);
  await expect(page.getByLabel("Markdown 源码")).toHaveValue("");

  await page.goBack();
  await showSource(page);
  await expect(source).toHaveValue(/欢迎/);
  const displayMode = page.getByLabel("引用 r1 展示方式");
  await displayMode.selectOption("DOWNLOAD");
  await page.getByRole("link", { name: "课程设置" }).click();
  await expect(dialog).toBeVisible();
  await dialog.getByRole("button", { name: "取消" }).click();
  await expect(page).toHaveURL(new RegExp(`/sections/${first}$`));
  await expect(displayMode).toHaveValue("DOWNLOAD");

  await page.getByRole("link", { name: "课程设置" }).click();
  await expect(dialog).toBeVisible();
  await dialog.getByRole("button", { name: "确认离开" }).click();
  await expect(page).toHaveURL(new RegExp(`/teacher/courses/${courseId}$`));

  await page.getByRole("link", { name: "小节正文" }).click();
  await showSource(page);
  await expect(source).toHaveValue(/欢迎/);
  await source.fill('## 已保存正文\n\n::material{ref="r1"}\n');
  await page.getByRole("button", { name: "保存小节正文" }).click();
  await expect(page.getByText("小节正文已保存。")).toBeVisible();
  await courseTree(page).getByRole("link", { name: "第二节" }).click();
  await expect(page).toHaveURL(new RegExp(`/sections/${second}$`));
  await expect(dialog).toHaveCount(0);
});

test("所见即所得、源码与预览互斥切换且不改动源字符串", async ({ page }) => {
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
  await expect(page.getByLabel("Markdown 源码")).toHaveCount(0);
  await expect(page.locator(".section-editor .markdown-preview")).toHaveCount(0);
  const initialRevision = courses.state.drafts.get(courses.courseIds.draft).draftRevision;
  await showSource(page);
  const source = page.getByLabel("Markdown 源码");
  await expect(source).toHaveValue('## 欢迎\n\n这是第一节正文。\n\n::material{ref="r1"}\n');
  const original = await source.inputValue();
  await page.getByRole("button", { name: "预览" }).click();
  await expect(page.locator(".section-editor .markdown-preview")).toBeVisible();
  await expect(page.getByRole("button", { name: "预览" })).toHaveAttribute("aria-pressed", "true");
  await expect(page.getByLabel("Markdown 源码")).toHaveCount(0);
  await expect(page.locator(".wysiwyg-editor")).toHaveCount(0);
  await page.getByRole("button", { name: "所见即所得" }).click();
  await expect(page.locator(".wysiwyg-editor")).toBeVisible();
  await expect(page.locator(".section-editor .markdown-preview")).toHaveCount(0);
  await expect(page.getByLabel("Markdown 源码")).toHaveCount(0);
  await page.getByRole("button", { name: "源码" }).click();
  await expect(source).toHaveValue(original);
  await expect(page.locator(".section-editor .markdown-preview")).toHaveCount(0);
  expect(courses.state.drafts.get(courses.courseIds.draft).draftRevision).toBe(initialRevision);
});

test("工具栏所见即所得输入经源码与预览保存", async ({ page }) => {
  const account = createAccountDouble();
  await account.attach(page);
  const courses = createCourseAuthoringDouble();
  await courses.attach(page);
  await signIn(page);
  await page.goto(`/teacher/courses/${courses.courseIds.draft}/sections/${courses.sectionTwoId}`);
  const editor = page.locator(".wysiwyg-editor");
  await expect(page.getByRole("button", { name: "所见即所得" })).toHaveAttribute(
    "aria-pressed",
    "true",
  );
  await expect(editor).toBeVisible();

  await editor.click();
  await page.keyboard.type("学习目标");
  await page.getByRole("button", { name: "标题 2" }).click();
  await expect(editor.locator("h2")).toHaveText("学习目标");
  await expect(editor).toBeFocused();
  await page.keyboard.press("End");
  await page.keyboard.press("Enter");
  await page.getByRole("button", { name: "项目符号列表" }).click();
  await expect(editor).toBeFocused();
  await page.keyboard.type("条目一");
  await page.keyboard.press("Enter");
  await page.keyboard.type("条目二");
  await page.keyboard.press("Enter");
  await page.keyboard.press("Enter");
  await page.getByRole("button", { name: "粗体" }).click();
  await expect(editor).toBeFocused();
  await page.keyboard.type("重点");
  await page.getByRole("button", { name: "粗体" }).click();
  await expect(editor).toBeFocused();
  await page.keyboard.type("说明");
  await page.keyboard.press("Enter");
  await page.keyboard.type("链接文字");
  await editor.getByText("链接文字", { exact: true }).click({ clickCount: 3 });
  await page.getByRole("button", { name: "链接", exact: true }).click();
  await page.getByLabel("链接地址").fill("https://example.com/guide");
  await page.getByRole("button", { name: "应用链接" }).click();
  await expect(editor.locator('a[href="https://example.com/guide"]')).toContainText("链接文字");
  await page.getByRole("button", { name: "链接", exact: true }).click();
  await page.getByLabel("链接地址").fill("javascript:alert(1)");
  await page.getByRole("button", { name: "应用链接" }).click();
  await expect(page.getByRole("alert")).toContainText(
    "链接地址仅支持 http、https、mailto 或站内路径",
  );
  await expect(editor.locator('a[href^="javascript"]')).toHaveCount(0);
  await page.getByRole("button", { name: "取消" }).click();

  await page.getByRole("button", { name: "源码" }).click();
  const source = page.getByLabel("Markdown 源码");
  await expect(source).toHaveValue(/## 学习目标/);
  const markdown = await source.inputValue();
  expect(markdown).toContain("## 学习目标");
  expect(markdown).toContain("- 条目一");
  expect(markdown).toContain("- 条目二");
  expect(markdown).toContain("**重点**");
  expect(markdown).toContain("[链接文字](https://example.com/guide)");
  expect(markdown).not.toContain("javascript:");
  expect(courses.state.drafts.get(courses.courseIds.draft).draftRevision).toBe(3);

  await page.getByRole("button", { name: "预览" }).click();
  const preview = page.locator(".section-editor .markdown-preview");
  await expect(preview).toContainText("学习目标");
  await expect(preview).toContainText("条目一");
  await expect(preview.locator("a")).toHaveAttribute("href", "https://example.com/guide");
  await page.getByRole("button", { name: "保存小节正文" }).click();
  await expect(page.getByText("小节正文已保存。")).toBeVisible();
  expect(courses.state.bodies.get(courses.sectionTwoId).bodyMarkdown).toBe(markdown);
  expect(courses.state.drafts.get(courses.courseIds.draft).draftRevision).toBe(4);
});

test("所见即所得插入资料保留光标并可删除同步引用", async ({ page }) => {
  const account = createAccountDouble();
  await account.attach(page);
  const courses = createCourseAuthoringDouble();
  await courses.attach(page);
  await signIn(page);
  await page.goto(`/teacher/courses/${courses.courseIds.draft}/sections/${courses.sectionId}`);
  const editor = page.locator(".wysiwyg-editor");
  await expect(editor).toBeVisible();
  await expect(page.locator('.material-node[data-reference-id="r1"]')).toContainText("图片");

  await editor.getByText("这是第一节正文。").click();
  await page.keyboard.press("End");
  await chooseMaterial(page, "课程讲义.pdf");
  await expect(page.getByText("已绑定资料并插入引用，请保存小节正文。")).toBeVisible();
  await expect(page.locator(".material-node")).toHaveCount(2);
  await expect(editor).toBeFocused();
  await page.keyboard.type("继续编辑");
  await expect(editor).toContainText("继续编辑");

  await page.getByRole("button", { name: "源码" }).click();
  const source = page.getByLabel("Markdown 源码");
  const sourceValue = await source.inputValue();
  const markerIds = [...sourceValue.matchAll(/::material\{ref="([^"]+)"\}/gu)].map(
    (match) => match[1],
  );
  expect(markerIds).toContain("r1");
  expect(markerIds).toHaveLength(2);
  expect(sourceValue).toContain("继续编辑");
  const newReferenceId = markerIds.find((id) => id !== "r1");
  await expect(page.locator(".reference-list")).toContainText("课程讲义.pdf");
  await expect(page.getByLabel(`引用 ${newReferenceId} 展示方式`)).toHaveValue("PDF");

  await page.getByRole("button", { name: "保存小节正文" }).click();
  await expect(page.getByText("小节正文已保存。")).toBeVisible();
  expect(courses.state.bodies.get(courses.sectionId).references).toHaveLength(2);

  await page.getByRole("button", { name: "所见即所得" }).click();
  await expect(page.locator(".wysiwyg-editor")).toBeVisible();
  await page.getByLabel("引用 r1 展示方式").selectOption("DOWNLOAD");
  await expect(page.locator('.material-node[data-reference-id="r1"]')).toContainText("下载");
  await page
    .locator(`.material-node[data-reference-id="${newReferenceId}"]`)
    .getByRole("button", { name: `删除资料引用 ${newReferenceId}` })
    .click();
  await expect(page.locator(".material-node")).toHaveCount(1);
  await expect(page.locator(".reference-list")).not.toContainText("课程讲义.pdf");

  await page.getByRole("button", { name: "源码" }).click();
  await expect(source).not.toHaveValue(new RegExp(newReferenceId));
  await expect(source).toHaveValue(/::material\{ref="r1"\}/);
  await page.getByRole("button", { name: "保存小节正文" }).click();
  await expect(page.getByText("小节正文已保存。")).toBeVisible();
  const saved = courses.state.bodies.get(courses.sectionId);
  expect(saved.references).toHaveLength(1);
  expect(saved.references[0].referenceId).toBe("r1");
  expect(saved.references[0].displayMode).toBe("DOWNLOAD");
  expect(saved.bodyMarkdown).not.toContain(newReferenceId);
});

test("所见即所得冲突后可明确合并或放弃并同步最新正文", async ({ page }) => {
  const account = createAccountDouble();
  await account.attach(page);
  const courses = createCourseAuthoringDouble();
  await courses.attach(page);
  await signIn(page);
  const courseId = courses.courseIds.draft;
  await page.goto(`/teacher/courses/${courseId}/sections/${courses.sectionId}`);
  const editor = page.locator(".wysiwyg-editor");
  await expect(editor).toBeVisible();

  await editor.getByText("这是第一节正文。").click({ clickCount: 3 });
  await page.keyboard.press("ArrowRight");
  await page.keyboard.type(" 本地修改");
  await expect(editor).toContainText("本地修改");
  courses.bumpRevision();
  await page.getByRole("button", { name: "保存小节正文" }).click();
  await expect(page.getByText(/草稿已被其他编辑更新，保存已暂停/)).toBeVisible();
  await expect(page.getByRole("button", { name: "保存小节正文" })).toBeDisabled();
  await expect(editor).toContainText("本地修改");
  await page.getByRole("button", { name: "保留我的内容并基于最新版本合并" }).click();
  await expect(page.getByText(/已载入最新正文版本/)).toBeVisible();
  await expect(editor).toContainText("本地修改");
  await page.getByRole("button", { name: "保存小节正文" }).click();
  await expect(page.getByText("小节正文已保存。")).toBeVisible();
  expect(courses.state.bodies.get(courses.sectionId).bodyMarkdown).toContain("本地修改");

  await editor.getByText("本地修改", { exact: false }).click({ clickCount: 3 });
  await page.keyboard.press("ArrowRight");
  await page.keyboard.type(" 不应保留");
  await expect(editor).toContainText("不应保留");
  courses.bumpRevision();
  await page.getByRole("button", { name: "保存小节正文" }).click();
  await expect(page.getByText(/草稿已被其他编辑更新，保存已暂停/)).toBeVisible();
  await page.getByRole("button", { name: "放弃本地修改并加载最新正文" }).click();
  await expect(editor).toContainText("本地修改");
  await expect(editor).not.toContainText("不应保留");
  await expect(page.locator('.material-node[data-reference-id="r1"]')).toBeVisible();
  await expect(page.getByRole("button", { name: "保存小节正文" })).toBeEnabled();
});

test("所见即所得往返保留嵌套列表、代码语言、链接与代码内资料字样", async ({ page }) => {
  const account = createAccountDouble();
  await account.attach(page);
  const courses = createCourseAuthoringDouble();
  await courses.attach(page);
  const body = courses.state.bodies.get(courses.sectionId);
  const richMarkdown = [
    "- 一级",
    "  - 二级",
    "",
    "1. 第一",
    "2. 第二",
    "",
    "```ts",
    '::material{ref="r1"}',
    "[文档](https://example.com/inside)",
    "```",
    "",
    "[课程文档](https://example.com/guide)",
    "",
    '::material{ref="r1"}',
    "",
  ].join("\n");
  body.bodyMarkdown = richMarkdown;
  await signIn(page);
  await page.goto(`/teacher/courses/${courses.courseIds.draft}/sections/${courses.sectionId}`);
  await expect(page.getByRole("button", { name: "所见即所得" })).toHaveAttribute(
    "aria-pressed",
    "true",
  );
  const editor = page.locator(".wysiwyg-editor");
  await expect(editor.locator("ul ul")).toContainText("二级");
  await expect(editor.locator("ol")).toContainText("第一");
  await expect(editor.locator('a[href="https://example.com/guide"]')).toContainText("课程文档");
  await expect(editor.locator('.material-node[data-reference-id="r1"]')).toBeVisible();
  await expect(editor.locator("pre code")).toContainText('::material{ref="r1"}');
  await expect(editor.locator("pre code")).toContainText("[文档](https://example.com/inside)");
  await expect(editor.locator('a[href="https://example.com/inside"]')).toHaveCount(0);

  await page.getByRole("button", { name: "源码" }).click();
  const source = page.getByLabel("Markdown 源码");
  await expect(source).toHaveValue(richMarkdown);
  await page.getByRole("button", { name: "所见即所得" }).click();
  await editor.getByText("课程文档", { exact: true }).click({ clickCount: 3 });
  await page.keyboard.press("ArrowRight");
  await page.keyboard.type(" 补充");
  await page.getByRole("button", { name: "源码" }).click();
  const editedMarkdown = await source.inputValue();
  expect(editedMarkdown).toContain("```ts");
  expect(editedMarkdown).toContain('::material{ref="r1"}\n[文档](https://example.com/inside)');
  expect(editedMarkdown).toContain("[课程文档](https://example.com/guide)");
  expect(editedMarkdown).toContain("- 一级\n  - 二级");
  expect(editedMarkdown).toContain('::material{ref="r1"}');
  expect(editedMarkdown).toContain("补充");
  expect(courses.state.drafts.get(courses.courseIds.draft).draftRevision).toBe(3);
  await page.getByRole("button", { name: "保存小节正文" }).click();
  await expect(page.getByText("小节正文已保存。")).toBeVisible();
  expect(courses.state.bodies.get(courses.sectionId).bodyMarkdown).toBe(editedMarkdown);

  await page.getByRole("button", { name: "所见即所得" }).click();
  await expect(page.locator(".wysiwyg-editor")).toBeVisible();
  await expect(page.locator(".material-node")).toHaveCount(1);
  await page.getByRole("button", { name: "删除资料引用 r1" }).click();
  await expect(page.locator(".material-node")).toHaveCount(0);
  await expect(page.locator(".reference-panel")).toContainText("本节还没有资料引用");
  await page.getByRole("button", { name: "源码" }).click();
  const afterDelete = await page.getByLabel("Markdown 源码").inputValue();
  expect(afterDelete).toContain('```ts\n::material{ref="r1"}\n[文档](https://example.com/inside)');
  expect(afterDelete.match(/^::material\{ref="r1"\}$/gmu)).toHaveLength(1);
  await page.getByRole("button", { name: "保存小节正文" }).click();
  await expect(page.getByText("小节正文已保存。")).toBeVisible();
  const savedAfterDelete = courses.state.bodies.get(courses.sectionId);
  expect(savedAfterDelete.references).toHaveLength(0);
  expect(savedAfterDelete.bodyMarkdown).toContain(
    '```ts\n::material{ref="r1"}\n[文档](https://example.com/inside)',
  );
});

test("旧资料标记分隔不一致时保留正文且切换模式不弄脏草稿", async ({ page }) => {
  const account = createAccountDouble();
  await account.attach(page);
  const courses = createCourseAuthoringDouble();
  await courses.attach(page);
  const legacy = '## 旧数据\n\n第一段正文\n::material{ref="r1"}\n第二段正文';
  courses.state.bodies.get(courses.sectionId).bodyMarkdown = legacy;
  await signIn(page);
  const courseId = courses.courseIds.draft;
  await page.goto(`/teacher/courses/${courseId}/sections/${courses.sectionId}`);
  await expect(page.getByRole("button", { name: "所见即所得" })).toHaveAttribute(
    "aria-pressed",
    "true",
  );
  const editor = page.locator(".wysiwyg-editor");
  await expect(editor).toContainText("第一段正文");
  await expect(editor).toContainText("第二段正文");
  await expect(editor.locator('.material-node[data-reference-id="r1"]')).toBeVisible();
  await page.getByRole("button", { name: "源码" }).click();
  const source = page.getByLabel("Markdown 源码");
  await expect(source).toHaveValue(legacy);
  await page.getByRole("button", { name: "预览" }).click();
  const preview = page.locator(".section-editor .markdown-preview");
  await expect(preview).toContainText("第一段正文");
  await expect(preview).toContainText("第二段正文");
  await expect(preview.locator(".markdown-material-card")).toContainText("图片");
  await page.getByRole("button", { name: "所见即所得" }).click();
  await expect(page.locator(".wysiwyg-editor")).toContainText("第一段正文");
  await page.getByRole("button", { name: "源码" }).click();
  await expect(source).toHaveValue(legacy);
  expect(courses.state.drafts.get(courseId).draftRevision).toBe(3);
  await page.getByRole("link", { name: "课程设置" }).click();
  await expect(page).toHaveURL(new RegExp(`/teacher/courses/${courseId}$`));
  await expect(page.getByRole("dialog", { name: "存在未保存的修改" })).toHaveCount(0);
});

test("不受支持或会丢失语义的正文自动退回源码并解释原因", async ({ page }) => {
  const account = createAccountDouble();
  await account.attach(page);
  const courses = createCourseAuthoringDouble();
  await courses.attach(page);
  const unsafeMarkup = [
    "<script>alert(1)</script>",
    "",
    "[危险链接](javascript:alert(1))",
    "",
    '::material{ref="r1"}',
    "",
  ].join("\n");
  courses.state.bodies.get(courses.sectionId).bodyMarkdown = unsafeMarkup;
  const tableMarkdown = [
    "| 列 | 值 |",
    "| --- | --- |",
    "| 甲 | 乙 |",
    "",
    '::material{ref="r1"}',
    "",
  ].join("\n");
  const secondBody = courses.state.bodies.get(courses.sectionTwoId);
  secondBody.bodyMarkdown = tableMarkdown;
  secondBody.references = [
    {
      referenceId: "r1",
      logicalFileId: "11111111-1111-4111-8111-111111111111",
      displayMode: "IMAGE",
    },
  ];
  await signIn(page);
  const courseId = courses.courseIds.draft;
  await page.goto(`/teacher/courses/${courseId}/sections/${courses.sectionId}`);
  await expect(page.getByRole("button", { name: "源码" })).toHaveAttribute("aria-pressed", "true");
  await expect(page.getByRole("button", { name: "所见即所得" })).toHaveAttribute(
    "aria-pressed",
    "false",
  );
  const reason = page.locator("#wysiwyg-unavailable-reason");
  await expect(reason).toContainText("原始 HTML");
  await expect(reason).toContainText("保留原文");
  const source = page.getByLabel("Markdown 源码");
  await expect(source).toHaveValue(unsafeMarkup);
  await page.getByRole("button", { name: "所见即所得" }).click();
  await expect(source).toHaveValue(unsafeMarkup);
  await expect(page.getByRole("button", { name: "源码" })).toHaveAttribute("aria-pressed", "true");
  await expect(reason).toContainText("原始 HTML");
  await page.getByRole("button", { name: "预览" }).click();
  const preview = page.locator(".section-editor .markdown-preview");
  await expect(preview).toContainText("<script>alert(1)</script>");
  await expect(preview.locator("script")).toHaveCount(0);
  await expect(preview.locator('a[href^="javascript"]')).toHaveCount(0);
  await page.getByRole("button", { name: "源码" }).click();
  await expect(source).toHaveValue(unsafeMarkup);

  await courseTree(page).getByRole("link", { name: "第二节" }).click();
  await expect(page).toHaveURL(new RegExp(`/sections/${courses.sectionTwoId}$`));
  await expect(page.getByRole("button", { name: "源码" })).toHaveAttribute("aria-pressed", "true");
  await expect(page.getByLabel("Markdown 源码")).toHaveValue(tableMarkdown);
  await expect(page.locator("#wysiwyg-unavailable-reason")).toContainText("表格");
  await expect(page.locator("#wysiwyg-unavailable-reason")).toContainText("保留原文");
  expect(courses.state.drafts.get(courseId).draftRevision).toBe(3);
});

test("空目录与失效小节可以恢复", async ({ page }) => {
  const account = createAccountDouble();
  await account.attach(page);
  const courses = createCourseAuthoringDouble();
  await courses.attach(page);
  await signIn(page);
  await page.goto("/teacher");
  await page.getByRole("button", { name: "创建课程" }).click();
  await page.getByLabel("课程名称", { exact: true }).fill("空目录恢复课程");
  await page.locator("form").getByRole("button", { name: "创建课程" }).click();
  await expect(page.getByRole("heading", { name: "空目录恢复课程", level: 2 })).toBeVisible();
  const emptyCourseId = new URL(page.url()).pathname.split("/").pop();

  await page.goto(`/teacher/courses/${emptyCourseId}/sections`);
  await expect(page.getByText(/目录中还没有章节或小节/)).toBeVisible();
  await page.getByRole("main").getByRole("link", { name: "前往目录结构" }).first().click();
  await expect(page).toHaveURL(new RegExp(`/teacher/courses/${emptyCourseId}\\?tab=structure$`));
  await expect(page.getByRole("tab", { name: "目录结构" })).toHaveAttribute(
    "aria-selected",
    "true",
  );

  const courseId = courses.courseIds.draft;
  const invalidSection = "cccccccc-cccc-4ccc-8ccc-cccccccccc99";
  await page.goto(`/teacher/courses/${courseId}/sections/${invalidSection}`);
  await expect(page.getByRole("heading", { name: "小节不存在" })).toBeVisible();
  await expect(page.getByLabel("Markdown 源码")).toHaveCount(0);
  await page.getByRole("link", { name: "打开第一节" }).click();
  await expect(page).toHaveURL(new RegExp(`/sections/${courses.sectionId}$`));
  await showSource(page);
  await expect(page.getByLabel("Markdown 源码")).toHaveValue(/欢迎/);
});

test("节编辑深链需要教师权限并在登录后恢复", async ({ page }) => {
  const account = createAccountDouble();
  await account.attach(page);
  const courses = createCourseAuthoringDouble();
  await courses.attach(page);
  const target = `/teacher/courses/${courses.courseIds.draft}/sections/${courses.sectionId}`;
  await page.goto(target);
  await page.waitForURL(/\/login\?/);
  expect(new URL(page.url()).searchParams.get("redirect")).toBe(target);
  await page.getByLabel("邮箱").fill("teacher@example.test");
  await page.getByLabel("密码").fill("mock-pass-1234");
  await page.getByRole("button", { name: "登录", exact: true }).click();
  await page.waitForURL((url) => url.pathname === target);
  await showSource(page);
  await expect(page.getByLabel("Markdown 源码")).toHaveValue(/欢迎/);
  await expect(courseTree(page).getByRole("link", { name: "第一节" })).toHaveAttribute(
    "aria-current",
    "page",
  );
});

test("学生直达节编辑链接时不得读取草稿", async ({ page }) => {
  const account = createAccountDouble();
  account.signInAs("student@example.test");
  await account.attach(page);
  const drafts = [];
  page.on("request", (request) => {
    if (request.url().includes("/draft")) drafts.push(request.url());
  });
  await page.goto(
    "/teacher/courses/aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaa1/sections/cccccccc-cccc-4ccc-8ccc-ccccccccccc2",
  );
  await expect(page).toHaveURL(/\/forbidden$/);
  expect(drafts).toHaveLength(0);
});

test("窄屏切节时确认框可操作，取消后保留草稿和地址", async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 844 });
  const account = createAccountDouble();
  account.signInAs("teacher@example.test");
  await account.attach(page);
  await createCourseAuthoringDouble().attach(page);
  await page.goto(
    "/teacher/courses/aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaa1/sections/cccccccc-cccc-4ccc-8ccc-ccccccccccc2",
  );
  await showSource(page);
  const source = page.getByLabel("Markdown 源码");
  await expect(source).toBeEnabled();
  await source.fill("未保存的第二节");
  await page.getByRole("button", { name: "打开章节目录" }).click();
  await page.getByRole("dialog").getByRole("link", { name: "第一节" }).click();
  await page.getByRole("dialog").getByRole("button", { name: "取消" }).click();
  await expect(source).toHaveValue("未保存的第二节");
  await expect(page).toHaveURL(
    "/teacher/courses/aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaa1/sections/cccccccc-cccc-4ccc-8ccc-ccccccccccc2",
  );
});

test("节编辑会话失效会清理内容并跳转登录保留回跳路径", async ({ page }) => {
  const account = createAccountDouble();
  await account.attach(page);
  const courses = createCourseAuthoringDouble();
  await courses.attach(page);
  await signIn(page);
  const target = `/teacher/courses/${courses.courseIds.draft}/sections/${courses.sectionId}`;
  await page.goto(target);
  await showSource(page);
  await expect(page.getByLabel("Markdown 源码")).toHaveValue(/欢迎/);
  courses.failNextSectionSave();
  await page.getByLabel("Markdown 源码").fill("## 未保存内容");
  await page.getByRole("button", { name: "保存小节正文" }).click();
  await page.waitForURL(/\/login\?/);
  expect(new URL(page.url()).searchParams.get("redirect")).toBe(target);
  await expect(page.getByLabel("Markdown 源码")).toHaveCount(0);
});

test("陈旧 draftRevision 冲突保留未保存内容并刷新版本", async ({ page }) => {
  const account = createAccountDouble();
  await account.attach(page);
  const courses = createCourseAuthoringDouble();
  await courses.attach(page);
  await signIn(page);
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
  await signIn(page);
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
  await signIn(page);
  await openCourse(page, "示例课程");
  await openSectionWorkspace(page);
  await expect(page.getByLabel("Markdown 源码")).toHaveValue(/欢迎/);

  const secondPage = await page.context().newPage();
  await account.attach(secondPage);
  await courses.attach(secondPage);
  await openCourse(secondPage, "示例课程");
  await openSectionWorkspace(secondPage);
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
  await signIn(page);
  await openCourse(page, "示例课程");
  await openSectionWorkspace(page);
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
  await signIn(page);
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

  await openSectionWorkspace(page);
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
  await signIn(page);
  await openCourse(page, "示例课程");
  await openSectionWorkspace(page);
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

for (const [code, reason] of [
  ["INDEX_VERIFICATION_FAILED", "课程搜索索引未通过核验。"],
  ["INDEX_EXECUTION_FAILED", "课程搜索索引构建失败。"],
  ["INDEX_NOT_VERIFIED", "暂时无法确认课程搜索索引的核验结果。"],
  ["EMBEDDING_TIMEOUT", "处理课程内容时，语义分析服务响应超时。"],
  ["UNKNOWN_INDEX_FAILURE", "暂时无法确定具体原因。"],
  [null, "暂时无法确定具体原因。"],
]) {
  test(`教师端发布失败显示中文原因且没有重试入口：${code ?? "无失败码"}`, async ({ page }) => {
    const account = createAccountDouble();
    await account.attach(page);
    const courses = createCourseAuthoringDouble();
    courses.setPublicationFailed(code);
    await courses.attach(page);
    await signIn(page);
    await openCourse(page, "已上线课程");
    await page.getByRole("tab", { name: "审核与发布" }).click();
    await expect(page.getByRole("alert")).toHaveText(`课程发布失败。${reason}请联系管理员处理。`);
    await expect(page.locator("body")).not.toContainText(code ?? "null");
    await expect(page.getByRole("button", { name: "重试发布" })).toHaveCount(0);
  });
}

for (const [code, reason] of [
  ["BINDING_MATERIAL_NOT_AVAILABLE", "绑定的资料当前不可用。"],
  ["UNKNOWN_BUSINESS_FAILURE", "暂时无法确定具体原因。"],
]) {
  test(`教师端发布候选失效显示原因且不能重试：${code}`, async ({ page }) => {
    const account = createAccountDouble();
    await account.attach(page);
    const courses = createCourseAuthoringDouble();
    courses.setPublicationInvalidated(code);
    await courses.attach(page);
    await signIn(page);
    await openCourse(page, "已上线课程");
    await page.getByRole("tab", { name: "审核与发布" }).click();
    await expect(page.getByRole("alert")).toHaveText(
      `发布候选已失效，请修改草稿后重新送审。${reason}`,
    );
    await expect(page.locator("body")).not.toContainText(code);
    await expect(page.getByRole("button", { name: "重试发布" })).toHaveCount(0);
  });
}

test("教师预检查列表不重复展示发布状态项", async ({ page }) => {
  const account = createAccountDouble();
  await account.attach(page);
  const courses = createCourseAuthoringDouble();
  courses.setSubmissionPrecheck([
    { code: "PUBLICATION_FAILED", message: "发布失败（PRE_LEAK_CODE），管理员可重试。" },
    { code: "BINDING_CHECK", message: "资料绑定检查通过。" },
  ]);
  await courses.attach(page);
  await signIn(page);
  await openCourse(page, "示例课程");
  await page.getByRole("tab", { name: "审核与发布" }).click();
  await page.getByRole("button", { name: "提交首次上线审核" }).click();
  await expect(page.getByText("审核申请已提交。")).toBeVisible();
  const list = page.locator(".precheck-list");
  await expect(list).toContainText("BINDING_CHECK");
  await expect(list).not.toContainText("PUBLICATION_FAILED");
  const bodyText = await page.locator("body").innerText();
  expect(bodyText).not.toContain("PRE_LEAK_CODE");
});
