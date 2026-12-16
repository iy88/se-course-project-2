import { mkdirSync } from "node:fs";
import { resolve } from "node:path";
import { expect, test } from "@playwright/test";
import { mockAdminApi } from "./support/admin-api.mjs";
import { createCourseReviewDouble } from "./support/course-review-api.mjs";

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

test("captures admin course review evidence", async ({ page }) => {
  const reviews = createCourseReviewDouble();
  const server = await mockAdminApi(page, { invitations: reviews });
  server.signInAs("ADMIN");
  await page.goto("/courses");
  await expect(page.getByRole("heading", { name: "课程审核" })).toBeVisible();
  await capture(page, "08-admin-course-review-queue");

  await page.getByRole("button", { name: "详情" }).click();
  await expect(page.getByRole("heading", { name: "课程审核详情" })).toBeVisible();
  await capture(page, "09-admin-course-review-detail");

  await page.locator('section[aria-label="审核决定"] select').first().selectOption("REJECT");
  await page.getByLabel(/驳回理由/).fill("请补充课程简介");
  await page.getByLabel("要求修改并创建维护待办").check();
  await page.getByLabel(/修改要求/).fill("补充课程简介后再提交");
  await capture(page, "10-admin-course-review-reject");

  await page.getByRole("button", { name: "返回" }).click();
  await page.getByRole("tab", { name: "分类与标签" }).click();
  await expect(page.getByText("计算机基础")).toBeVisible();
  await capture(page, "11-admin-course-taxonomy");

  reviews.setUpdateScenario();
  await page.reload();
  await expect(page.locator("tbody tr").first()).toContainText("示例课程");
  await expect(page.locator("tbody tr").first()).toContainText("更新上线");
  await capture(page, "12-admin-review-update-queue");

  await page.getByRole("button", { name: "详情" }).click();
  await expect(page.getByRole("heading", { name: "课程审核详情" })).toBeVisible();
  await expect(page.locator('section[aria-label="送审差异"]')).toContainText("新增标签：新标签");
  await capture(page, "13-admin-review-update-detail");
  await capture(page, "14-admin-review-update-detail-narrow", narrow);

  reviews.setPublicationFailed();
  await page.setViewportSize(desktop);
  await page.reload();
  await page.getByRole("button", { name: "详情" }).click();
  const failedStatus = page.locator('section[aria-label="发布状态"]');
  await expect(failedStatus).toContainText(
    "课程发布失败。课程搜索索引未通过核验。请检查相关服务后重试发布。",
  );
  expect(await page.locator("body").innerText()).not.toContain("INDEX_VERIFICATION_FAILED");
  await capture(page, "15-admin-publication-failed-retry");
  await failedStatus.screenshot({ path: resolve(outputDirectory, "admin-failure-reason.png") });
  await capture(page, "17-admin-publication-failed-narrow", narrow);
  await page.setViewportSize(desktop);
  await page.getByRole("button", { name: "重试发布" }).click();
  await expect(page.getByText(/已受理发布重试/)).toBeVisible();
  await capture(page, "16-admin-publication-retry-accepted");

  reviews.setPublicationFailed("UNKNOWN_INDEX_FAILURE");
  await page.reload();
  await page.getByRole("button", { name: "详情" }).click();
  const unknownStatus = page.locator('section[aria-label="发布状态"]');
  await expect(unknownStatus).toContainText(
    "课程发布失败。暂时无法确定具体原因。请检查相关服务后重试发布。",
  );
  expect(await page.locator("body").innerText()).not.toContain("UNKNOWN_INDEX_FAILURE");
  await capture(page, "18-admin-publication-failed-unknown");

  reviews.setPublicationInvalidated("BINDING_MATERIAL_NOT_AVAILABLE");
  await page.reload();
  await page.getByRole("button", { name: "详情" }).click();
  const invalidatedStatus = page.locator('section[aria-label="发布状态"]');
  await expect(invalidatedStatus).toContainText(
    "发布候选已失效，需要修改草稿后重新送审。绑定的资料当前不可用。",
  );
  expect(await page.locator("body").innerText()).not.toContain("BINDING_MATERIAL_NOT_AVAILABLE");
  await expect(invalidatedStatus.getByRole("button", { name: "重试发布" })).toHaveCount(0);
  await capture(page, "19-admin-publication-invalidated");
});
