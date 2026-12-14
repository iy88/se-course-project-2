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

test.describe("教师课程编辑工作台", () => {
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
    await expect(page.locator(".markdown-material")).toContainText("资料引用");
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
});
