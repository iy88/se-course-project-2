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

function expectNonAdminRetryDenied(reviews) {
  const denied = reviews.handle(
    {
      method: "POST",
      path: `/admin/course-publications/${reviews.candidateId}/retry`,
      query: {},
      headers: { "Idempotency-Key": "non-admin-key" },
    },
    { session: { accountId: "33333333-3333-4333-8333-333333333333" } },
  );
  expect(denied.status).toBe(403);
  expect(denied.json.code).toBe("FORBIDDEN");
}

async function expectPublicationFailure(page, reviews, failureCode, reason) {
  const server = await mockAdminApi(page, { invitations: reviews });
  server.signInAs("ADMIN");
  await page.goto("/courses");
  await page.getByRole("button", { name: "详情" }).click();
  const status = page.locator('section[aria-label="发布状态"]');
  await expect(status).toHaveCount(1);
  await expect(status).toContainText(`课程发布失败。${reason}请检查相关服务后重试发布。`);
  const bodyText = await page.locator("body").innerText();
  expect(bodyText).not.toContain(failureCode);
  expect(bodyText).not.toContain("发布失败（");
  expect(bodyText).not.toContain("管理员可重试同一候选");
  const retry = status.getByRole("button", { name: "重试发布" });
  await expect(retry).toBeVisible();
  await retry.click();
  await expect(page.getByText(/已受理发布重试/)).toBeVisible();
  await expect(page.getByText(/第 2 次尝试/)).toBeVisible();
  expect(reviews.state.retryRequestKeys).toHaveLength(1);
  expect(reviews.state.retryRequestKeys[0]).toMatch(/^[0-9a-f-]{36}$/i);
  await retry.click();
  await expect(page.getByText(/第 2 次尝试/)).toBeVisible();
  await expect.poll(() => reviews.state.retryRequestKeys.length).toBe(2);
  expect(reviews.state.retryRequestKeys[1]).toBe(reviews.state.retryRequestKeys[0]);
  expectNonAdminRetryDenied(reviews);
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
});

test.describe("管理端课程发布", () => {
  test("已知发布失败码仅管理员可重试且整页不泄露原始码", async ({ page }) => {
    const reviews = createCourseReviewDouble();
    reviews.setPublicationFailed("INDEX_VERIFICATION_FAILED");
    await expectPublicationFailure(
      page,
      reviews,
      "INDEX_VERIFICATION_FAILED",
      "课程搜索索引未通过核验。",
    );
  });

  test("未知发布失败码仅管理员可重试且整页不泄露原始码", async ({ page }) => {
    const reviews = createCourseReviewDouble();
    reviews.setPublicationFailed("UNKNOWN_INDEX_FAILURE");
    await expectPublicationFailure(
      page,
      reviews,
      "UNKNOWN_INDEX_FAILURE",
      "暂时无法确定具体原因。",
    );
  });

  test("搜索依赖不可用时按结构化字段显示原因", async ({ page }) => {
    const reviews = createCourseReviewDouble();
    reviews.setPublicationFailed("INDEX_DEPENDENCY_UNAVAILABLE");
    await expectPublicationFailure(
      page,
      reviews,
      "INDEX_DEPENDENCY_UNAVAILABLE",
      "生成课程搜索索引所需的服务暂时不可用。",
    );
  });

  test("发布等待核验与候选作废只显示固定中文状态且不提供重试", async ({ page }) => {
    const reviews = createCourseReviewDouble();
    reviews.setPublicationPending();
    const server = await mockAdminApi(page, { invitations: reviews });
    server.signInAs("ADMIN");
    await page.goto("/courses");
    await page.getByRole("button", { name: "详情" }).click();
    const status = page.locator('section[aria-label="发布状态"]');
    await expect(status).toHaveCount(1);
    await expect(status).toContainText("课程发布正在等待核验");
    expect(await page.locator("body").innerText()).not.toContain("INDEX_PENDING");
    await expect(status.getByRole("button", { name: "重试发布" })).toHaveCount(0);

    reviews.setPublicationSuperseded();
    await page.reload();
    await page.getByRole("button", { name: "详情" }).click();
    const superseded = page.locator('section[aria-label="发布状态"]');
    await expect(superseded).toHaveCount(1);
    await expect(superseded).toContainText("发布候选已作废");
    expect(await page.locator("body").innerText()).not.toContain("SUPERSEDED_INTERNAL");
    await expect(superseded.getByRole("button", { name: "重试发布" })).toHaveCount(0);
  });

  test("发布预检查不在审核决定中重复展示且不泄露原始信息", async ({ page }) => {
    const reviews = createCourseReviewDouble();
    reviews.setPrecheck([
      { code: "PUBLICATION_FAILED", message: "发布失败（INDEX_LEAK_CODE），管理员可重试。" },
      { code: "BINDING_CHECK", message: "资料绑定检查通过。" },
    ]);
    reviews.state.request = {
      ...reviews.state.request,
      publishedContentId: reviews.candidateId,
    };
    reviews.state.publication = { attempt: 1, failed: true };
    const server = await mockAdminApi(page, { invitations: reviews });
    server.signInAs("ADMIN");
    await page.goto("/courses");
    await page.getByRole("button", { name: "详情" }).click();
    const status = page.locator('section[aria-label="发布状态"]');
    await expect(status).toHaveCount(1);
    await expect(status).toContainText(
      "课程发布失败。暂时无法确定具体原因。请检查相关服务后重试发布。",
    );
    const decision = page.locator('section[aria-label="审核决定"]');
    await expect(decision).toContainText("资料绑定检查通过。");
    await expect(decision).not.toContainText("PUBLICATION_FAILED");
    const bodyText = await page.locator("body").innerText();
    expect(bodyText).not.toContain("PUBLICATION_FAILED");
    expect(bodyText).not.toContain("INDEX_LEAK_CODE");
    expect(bodyText).not.toContain("管理员可重试同一候选");
  });
});

test("业务冲突失效只显示说明与下一步且不提供重试", async ({ page }) => {
  const reviews = createCourseReviewDouble();
  reviews.setPublicationInvalidated("BINDING_MATERIAL_NOT_AVAILABLE");
  const server = await mockAdminApi(page, { invitations: reviews });
  server.signInAs("ADMIN");
  await page.goto("/courses");
  await page.getByRole("button", { name: "详情" }).click();
  const status = page.locator('section[aria-label="发布状态"]');
  await expect(status).toHaveCount(1);
  await expect(status).toContainText("发布候选已失效，需要修改草稿后重新送审。");
  await expect(status).toContainText("绑定的资料当前不可用。");
  expect(await page.locator("body").innerText()).not.toContain("BINDING_MATERIAL_NOT_AVAILABLE");
  await expect(status.getByRole("button", { name: "重试发布" })).toHaveCount(0);

  reviews.setPublicationInvalidated("UNKNOWN_BUSINESS_FAILURE");
  await page.reload();
  await page.getByRole("button", { name: "详情" }).click();
  const unknown = page.locator('section[aria-label="发布状态"]');
  await expect(unknown).toContainText("暂时无法确定具体原因。");
  expect(await page.locator("body").innerText()).not.toContain("UNKNOWN_BUSINESS_FAILURE");
  await expect(unknown.getByRole("button", { name: "重试发布" })).toHaveCount(0);
});
