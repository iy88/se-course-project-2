import { expect, test } from "@playwright/test";
import { mockAdminApi } from "./support/admin-api.mjs";
import { createCourseReviewDouble } from "./support/course-review-api.mjs";

async function openCourseAdmin(page) {
  const reviews = createCourseReviewDouble();
  const server = await mockAdminApi(page, { invitations: reviews });
  server.signInAs("ADMIN");
  await page.goto("/courses");
  await expect(page.getByRole("heading", { name: "课程管理", level: 1 })).toBeVisible();
  return { server, reviews };
}

test.describe("管理端课程审核与目录", () => {
  test("审核列表、冻结详情与通过", async ({ page }) => {
    await openCourseAdmin(page);
    await expect(page.getByRole("heading", { name: "课程审核" })).toBeVisible();
    await expect(page.locator("tbody tr")).toHaveCount(1);
    await expect(page.locator("tbody tr").first()).toContainText("示例课程");
    await expect(page.locator("tbody tr").first()).toContainText("首次上线");
    await expect(page.locator("tbody tr").first()).toContainText("待审核");

    await page.getByRole("button", { name: "详情" }).click();
    await expect(page.getByRole("heading", { name: "课程审核详情" })).toBeVisible();
    await expect(page.getByText("送审冻结的课程简介。")).toBeVisible();
    await expect(page.getByText("示例讲义").first()).toBeVisible();
    await page.getByRole("button", { name: "通过申请" }).click();
    await expect(page.getByText("已通过课程审核申请。")).toBeVisible();

    await page.getByRole("button", { name: "返回" }).click();
    await expect(page.locator("tbody tr").first()).toContainText("已通过");
  });

  test("驳回并要求修改时校验修改要求", async ({ page }) => {
    await openCourseAdmin(page);
    await page.getByRole("button", { name: "详情" }).click();
    await page.locator('section[aria-label="审核决定"] select').first().selectOption("REJECT");
    await page.getByLabel(/驳回理由/).fill("请补充课程简介");
    await page.getByLabel("要求修改并创建维护待办").check();
    await page.getByRole("button", { name: "驳回申请" }).click();
    await expect(page.getByText("已标记要求修改，请填写修改要求。")).toBeVisible();
    await page.getByLabel(/修改要求/).fill("补充课程简介后再提交");
    await page.getByRole("button", { name: "驳回申请" }).click();
    await expect(page.getByText("已驳回课程审核申请。")).toBeVisible();
  });

  test("分类与标签目录可查询并保存排序", async ({ page }) => {
    await openCourseAdmin(page);
    await page.getByRole("tab", { name: "分类与标签" }).click();
    await expect(page.locator("tbody tr").first()).toContainText("计算机基础");
    await page.getByLabel("计算机基础 排序值").fill("5");
    await page.getByRole("button", { name: "保存排序" }).first().click();
    await expect(page.getByText(/已更新目录项/)).toBeVisible();
  });

  test("更新上线申请按课程名称识别并展示渲染正文与实际差异", async ({ page }) => {
    const reviews = createCourseReviewDouble();
    reviews.setUpdateScenario();
    const server = await mockAdminApi(page, { invitations: reviews });
    server.signInAs("ADMIN");
    await page.goto("/courses");
    await expect(page.locator("tbody tr").first()).toContainText("示例课程");
    await expect(page.locator("tbody tr").first()).toContainText("更新上线");
    await page.getByRole("button", { name: "详情" }).click();
    const diff = page.locator('section[aria-label="送审差异"]');
    await expect(diff).toContainText("新增章节「第二章（新增）」");
    await expect(diff).toContainText("新增小节");
    await expect(diff).toContainText("新增资料绑定");
    await expect(diff).toContainText("新增标签：新标签");
    await expect(diff).toContainText("标签改名提案：「算法」→「算法基础」");
    const candidate = page.locator('section[aria-label="送审冻结候选"]');
    await expect(candidate.locator(".markdown-preview").first()).toContainText("更新后的正文。");
    await expect(candidate.locator(".markdown-preview").first()).not.toContainText("::material");
    await expect(candidate.locator(".body-diff-row.is-added").first()).toContainText(
      "更新后的正文。",
    );
    await expect(candidate.locator(".body-diff-row.is-removed").first()).toContainText("旧正文。");
  });

  test("发布失败仅管理员可重试", async ({ page }) => {
    const reviews = createCourseReviewDouble();
    reviews.setPublicationFailed();
    const server = await mockAdminApi(page, { invitations: reviews });
    server.signInAs("ADMIN");
    await page.goto("/courses");
    await page.getByRole("button", { name: "详情" }).click();
    const status = page.locator('section[aria-label="发布状态"]');
    await expect(status).toContainText("发布失败（INDEX_VERIFICATION_FAILED）");
    await status.getByRole("button", { name: "重试发布" }).click();
    await expect(page.getByText(/已受理发布重试/)).toBeVisible();
    await expect(page.getByText(/第 2 次尝试/)).toBeVisible();

    const denied = reviews.handle(
      {
        method: "POST",
        path: `/admin/course-publications/${reviews.candidateId}/retry`,
        query: {},
        headers: {},
      },
      { session: { accountId: "33333333-3333-4333-8333-333333333333" } },
    );
    expect(denied.status).toBe(403);
    expect(denied.json.code).toBe("FORBIDDEN");
  });
});
