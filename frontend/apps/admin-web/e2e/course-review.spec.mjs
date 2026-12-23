import { expectBackHeading } from "../../../e2e/support/back-heading.mjs";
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

async function expectJointMaterialPreview(page) {
  const reviews = createCourseReviewDouble();
  reviews.setJointMaterials([
    {
      materialId: "22222222-2222-4222-8222-222222222231",
      materialVersionId: "44444444-4444-4444-8444-444444444431",
      materialFileId: "55555555-5555-4555-8555-555555555531",
      materialName: "联合审核资料",
      versionNo: 1,
      fileName: "joint.pdf",
      mediaType: "application/pdf",
      sizeBytes: 2048,
      materialUploadState: "CONFIRMED",
      materialExtractionState: "READY",
      materialVersionStatus: "PENDING_REVIEW",
      previewPath:
        "/api/v1/material-versions/44444444-4444-4444-8444-444444444431/preview?fileId=55555555-5555-4555-8555-555555555531",
    },
  ]);
  const server = await mockAdminApi(page, { invitations: reviews });
  server.signInAs("ADMIN");
  await page.goto("/courses");
  await expect(page.locator("tbody tr").first()).toContainText("等待核验与发布");
  await page.getByRole("button", { name: "详情" }).click();
  const section = page.locator('section[aria-label="随附资料版本"]');
  await expect(section).toContainText("联合审核资料");
  await expect(section).toContainText("提取完成");
  const preview = section.getByRole("link", { name: "joint.pdf" });
  await expect(preview.locator("svg")).toBeVisible();
  await expect(preview).toHaveAttribute("target", "_blank");
  await expect(preview).toHaveAttribute(
    "href",
    "/api/v1/material-versions/44444444-4444-4444-8444-444444444431/preview?fileId=55555555-5555-4555-8555-555555555531",
  );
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
    await expectBackHeading(page, "返回", "课程审核详情", "button");
    await expect(page.getByText("送审冻结的课程简介。")).toBeVisible();
    await expect(page.getByText("示例讲义").first()).toBeVisible();
    const cover = page.locator('section[aria-label="课程封面对比"]');
    await expect(cover).toBeVisible();
    await expect(cover.getByAltText("本次送审封面课程封面")).toBeVisible();
    await expect(cover.getByAltText("上一正式快照封面课程封面")).toHaveCount(0);
    await expect(page.locator('section[aria-label="上一正式快照"]')).toContainText(
      "首发申请没有上一正式快照。",
    );
    await expect(page.locator('section[aria-label="送审差异"]')).toContainText("示例课程");
    await expect(page.getByLabel("审核目标版本")).toHaveCount(0);
    await page.getByRole("button", { name: "通过申请" }).click();
    await expect(page.getByText("已通过课程审核申请。")).toBeVisible();

    await page.getByRole("button", { name: "返回" }).click();
    await expect(page.locator("tbody tr").first()).toContainText("已通过");
  });

  test("更新审核能辨认旧封面与移除", async ({ page }) => {
    const reviews = createCourseReviewDouble();
    reviews.setUpdateRemovesCover();
    const server = await mockAdminApi(page, { invitations: reviews });
    server.signInAs("ADMIN");
    await page.goto("/courses");
    await page.getByRole("button", { name: "详情" }).click();
    const cover = page.locator('section[aria-label="课程封面对比"]');
    await expect(cover.getByAltText("上一正式快照封面课程封面")).toBeVisible();
    await expect(cover.getByText("本次送审已移除封面")).toBeVisible();
    await expect(cover.getByAltText("本次送审封面课程封面")).toHaveCount(0);
    await expect(
      page
        .locator('section[aria-label="送审差异"]')
        .locator(".review-change")
        .filter({ hasText: "课程封面" })
        .getByRole("img", { name: "删除" }),
    ).toBeVisible();
  });

  test("驳回并要求修改时校验修改要求", async ({ page }) => {
    await openCourseAdmin(page);
    await page.getByRole("button", { name: "详情" }).click();
    await page.locator('section[aria-label="审核决定"] select').first().selectOption("REJECT");
    await page.getByLabel(/驳回理由/).fill("请补充课程简介");
    const scrollBefore = await page.evaluate(() => {
      window.scrollTo(0, document.documentElement.scrollHeight);
      const position = window.scrollY;
      window.dispatchEvent(new Event("blur"));
      window.dispatchEvent(new Event("focus"));
      return position;
    });
    expect(scrollBefore).toBeGreaterThan(0);
    await page.evaluate(
      () =>
        new Promise((resolve) =>
          requestAnimationFrame(() => requestAnimationFrame(() => resolve())),
        ),
    );
    expect(await page.evaluate(() => window.scrollY)).toBe(scrollBefore);
    await expect(page.getByLabel(/驳回理由/)).toHaveValue("请补充课程简介");
    await page.getByLabel("要求修改并创建维护待办").check();
    await page.getByRole("button", { name: "驳回申请" }).click();
    await expect(page.getByText("已标记要求修改，请填写修改要求。")).toBeVisible();
    await page.getByLabel(/修改要求/).fill("补充课程简介后再提交");
    const decision = page.waitForRequest(/review-requests\/[^/]+\/decisions$/);
    await page.getByRole("button", { name: "驳回申请" }).click();
    expect((await decision).postDataJSON()).toMatchObject({
      decision: "REJECT",
      targetRevision: 4,
    });
    await expect(page.getByText("已驳回课程审核申请。")).toBeVisible();
  });
});

test.describe("课程送审差异与原件", () => {
  test("更新上线申请按课程名称识别并展示渲染正文与实际差异", async ({ page }) => {
    const reviews = createCourseReviewDouble();
    reviews.setUpdateScenario();
    reviews.setPrecheck([{ code: "BINDING_CHECK", message: "资料绑定检查通过。" }]);
    const server = await mockAdminApi(page, { invitations: reviews });
    server.signInAs("ADMIN");
    await page.goto("/courses");
    await expect(page.locator("tbody tr").first()).toContainText("示例课程");
    await expect(page.locator("tbody tr").first()).toContainText("更新上线");
    await page.getByRole("button", { name: "详情" }).click();
    const diff = page.locator('section[aria-label="送审差异"]');
    await expect(
      diff
        .locator(".review-change")
        .filter({ hasText: "课程封面" })
        .getByRole("img", { name: "已修改" }),
    ).toBeVisible();
    const cover = page.locator('section[aria-label="课程封面对比"]');
    await expect(cover.getByAltText("上一正式快照封面课程封面")).toBeVisible();
    await expect(cover.getByAltText("本次送审封面课程封面")).toBeVisible();
    await expect(page.locator(".review-precheck")).toContainText("资料绑定检查通过。");
    await expect(page.locator(".review-previous summary")).toContainText("首次上线");
    await expect(page.locator("body")).not.toContainText(
      /FIRST_PUBLISH|BINDING_CHECK|IMAGE|DOWNLOAD/,
    );
    await expect(diff).toContainText("第二章（新增）");
    await expect(diff).toContainText("新增小节");
    const binding = diff.locator(".review-change").filter({ hasText: "示例讲义" });
    await expect(binding.getByRole("img", { name: "资料" })).toBeVisible();
    await expect(binding.getByRole("img", { name: "小节" })).toBeVisible();
    await expect(binding.getByRole("img", { name: "新增" })).toBeVisible();
    await expect(diff).not.toContainText("新增（新增小节）");
    await expect(diff).toContainText("新标签（待审核）");
    await expect(diff).not.toContainText(/PROPOSED|ACTIVE/);
    await expect(diff).toContainText("改名提案：算法 → 算法基础");
    const candidate = page.locator('section[aria-label="送审冻结候选"]');
    await expect(candidate.locator(".markdown-preview").first()).toContainText("更新后的正文。");
    await expect(candidate.locator(".markdown-preview").first()).not.toContainText("::material");
    await expect(candidate.locator(".body-diff-row.is-added").first()).toContainText(
      "更新后的正文。",
    );
    await expect(candidate.locator(".body-diff-row.is-removed").first()).toContainText("旧正文。");
  });

  test("未识别的目录状态不显示接口枚举", async ({ page }) => {
    const reviews = createCourseReviewDouble();
    reviews.setUpdateScenario();
    reviews.state.taxonomy.tags[1].status = "FUTURE_STATUS";
    const server = await mockAdminApi(page, { invitations: reviews });
    server.signInAs("ADMIN");
    await page.goto("/courses");
    await page.getByRole("button", { name: "详情" }).click();
    await expect(page.locator('section[aria-label="送审差异"]')).toContainText(
      "新标签（未知状态）",
    );
    await expect(page.locator("body")).not.toContainText("FUTURE_STATUS");
  });

  test("联合审核详情展示冻结资料版本与托管原件预览", async ({ page }) => {
    await expectJointMaterialPreview(page);
  });
});

test("站内通知跳转到待审课程详情并保留查询参数", async ({ page }) => {
  const reviews = createCourseReviewDouble();
  const server = await mockAdminApi(page, { invitations: reviews });
  server.signInAs("ADMIN");
  await page.goto("/notifications");
  const row = page.locator(".notification-item").filter({ hasText: "有新的课程审核申请等待审核" });
  await expect(row).toContainText("课程审核申请");
  await row.click({ position: { x: 42, y: 40 } });
  await expect.poll(() => server.state.notificationReadCalls.length).toBe(1);
  await expect(page).toHaveURL(new RegExp(`/courses\\?reviewRequestId=${reviews.requestId}$`));
  await expect(page.getByRole("heading", { name: "课程审核详情" })).toBeVisible();
  await page.reload();
  await expect(page).toHaveURL(new RegExp(`reviewRequestId=${reviews.requestId}`));
  await expect(page.getByRole("heading", { name: "课程审核详情" })).toBeVisible();
  await page.getByRole("button", { name: "返回" }).click();
  await expect(page).toHaveURL(/\/courses$/);
  await expect(page.getByRole("heading", { name: "课程审核" })).toBeVisible();
});

test.describe("管理端课程发布", () => {
  test("已知发布失败码仅管理员可重试且整页不泄露原始码", async ({ page }) => {
    const reviews = createCourseReviewDouble();
    reviews.setPublicationFailed("INDEX_EXECUTION_FAILED");
    await expectPublicationFailure(
      page,
      reviews,
      "INDEX_EXECUTION_FAILED",
      "课程搜索索引构建失败。",
    );
  });
});
