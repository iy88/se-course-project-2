import { attachCourseWithoutSectionHistory } from "./support/fake-recent-learning.mjs";
import { expectBackHeading } from "../../../e2e/support/back-heading.mjs";
import { expect, test } from "@playwright/test";
import { createAccountDouble } from "./support/fake-account-api.mjs";
import { createDiscoveryDouble } from "./support/fake-discovery-api.mjs";
import { READING_IDS, courseBindings, createReadingDouble } from "./support/fake-reading-api.mjs";

const coursePath = `/courses/${READING_IDS.courseId}`;
const sectionPath = (sectionId) => `${coursePath}/sections/${sectionId}`;
const toc = (page) => page.getByRole("navigation", { name: "课程目录" });
const imageReferenceId = "eeeeeeee-eeee-4eee-8eee-000000000002";
const downloadReferenceId = "eeeeeeee-eeee-4eee-8eee-000000000003";

async function signIn(page, email = "student@example.test") {
  await page.goto("/login");
  await page.getByLabel("邮箱").fill(email);
  await page.getByLabel("密码").fill("mock-pass-1234");
  await page.getByRole("button", { name: "登录", exact: true }).click();
  await expect(page).toHaveURL(/\/dashboard$/);
}

async function startReading(page) {
  const account = createAccountDouble();
  const reading = createReadingDouble();
  await account.attach(page);
  await reading.attach(page);
  await attachCourseWithoutSectionHistory(page);
  await signIn(page);
  return { account, reading };
}

test("无效的课程地址从左上角返回首页，无效小节从标题左侧返回目录", async ({ page }) => {
  await createDiscoveryDouble().attach(page);
  await startReading(page);
  await page.goto("/courses/invalid");
  await expect(page.getByRole("heading", { name: "页面未找到" })).toBeVisible();
  const home = page.getByRole("link", { name: "返回", exact: true });
  await expect(home).toHaveAttribute("href", "/");
  await expect(page.locator(".not-found-page > :first-child")).toHaveClass("back-link");
  await page.goto(sectionPath("invalid"));
  const sectionBack = await expectBackHeading(page, "返回课程目录", "无法打开本节");
  await sectionBack.click();
  await expect(page).toHaveURL(/\/courses$/);
});

test("the published outline numbers unnumbered titles on desktop and mobile", async ({ page }) => {
  await startReading(page);
  await page.route(`**${coursePath}/toc`, (route) =>
    route.fulfill({
      json: {
        courseId: READING_IDS.courseId,
        contentId: READING_IDS.contentId,
        chapters: [
          {
            chapterId: "aaaaaaaa-aaaa-4aaa-8aaa-000000000091",
            title: "基础",
            seq: 1,
            sections: [
              { sectionId: READING_IDS.sections.start, title: "准备开始", seq: 1 },
              { sectionId: READING_IDS.sections.concept, title: "1.2 第一个概念", seq: 2 },
              { sectionId: READING_IDS.sections.advanced, title: "最后一个名额由谁决定", seq: 3 },
            ],
          },
        ],
      },
    }),
  );
  await page.goto(coursePath);
  await expect(toc(page).getByText("1 基础", { exact: true })).toBeVisible();
  await expect(toc(page).getByRole("link", { name: "1.1 准备开始", exact: true })).toBeVisible();
  await expect(toc(page).getByRole("link", { name: "1.2 第一个概念", exact: true })).toBeVisible();
  await page.setViewportSize({ width: 1001, height: 740 });
  const heights = await toc(page)
    .locator(".reading-toc-link")
    .evaluateAll((links) => links.map((link) => link.clientHeight));
  expect(heights).toHaveLength(3);
  expect(new Set(heights).size).toBe(1);

  await page.setViewportSize({ width: 390, height: 844 });
  await page.getByRole("button", { name: "打开导航" }).click();
  const mobileToc = toc(page.getByRole("dialog", { name: "导航" }));
  await expect(mobileToc.getByText("1 基础", { exact: true })).toBeVisible();
  await expect(mobileToc.getByRole("link", { name: "1.1 准备开始", exact: true })).toBeVisible();
});

test("course home renders the outline and intro, and the narrow outline is a drawer", async ({
  page,
}) => {
  const { reading } = await startReading(page);
  await page.goto(coursePath);

  await expect(page.getByRole("heading", { name: "数据结构示例课", level: 1 })).toBeVisible();
  await expect(page.getByText("本课程用于验证课程阅读、预取与纠错入口。")).toBeVisible();
  await expect(toc(page).getByRole("link", { name: "1.1 准备开始" })).toBeVisible();
  await expect(toc(page).getByRole("link", { name: "2.2 附录" })).toBeVisible();
  await expect(toc(page).getByRole("heading", { name: "课程目录" })).toBeVisible();
  await expect(page.locator(".reading-section-head .reading-hero img")).toHaveAttribute(
    "src",
    `/api/v1/public/course-covers/${READING_IDS.courseId}`,
  );
  await expect(page.getByRole("link", { name: "开始学习" })).toBeVisible();
  await expect(page.getByRole("link", { name: "开始学习" })).toHaveAttribute(
    "href",
    sectionPath(READING_IDS.sections.start),
  );
  const cover = await page.locator(".reading-hero").boundingBox();
  const title = await page.getByRole("heading", { level: 1 }).boundingBox();
  expect(cover.width).toBeLessThanOrEqual(240);
  expect(cover.x).toBeGreaterThan(title.x + title.width);
  await expect(page.getByRole("link", { name: "返回课程目录" })).toHaveCount(0);
  expect(
    await page.evaluate(() => {
      const tocTop = document.querySelector(".reading-toc")?.getBoundingClientRect().top ?? NaN;
      const mainTop = document.querySelector(".reading-main")?.getBoundingClientRect().top ?? NaN;
      return Math.round(tocTop) === Math.round(mainTop);
    }),
  ).toBe(true);

  // The course home confirms the course only; a section confirmation belongs to the section route.
  await expect.poll(() => reading.visitCalls.length).toBe(1);
  expect(reading.visitCalls[0].sectionId).toBeUndefined();
  expect(reading.visitCalls[0].contentId).toBe(READING_IDS.contentId);
  expect(reading.visitCalls[0].visitId).toMatch(/^[a-f0-9-]{36}$/u);

  await page.setViewportSize({ width: 390, height: 844 });
  await expect(toc(page).getByRole("link", { name: "1.1 准备开始" })).toBeHidden();
  await page.getByRole("button", { name: "打开导航" }).click();
  const menu = page.getByRole("dialog", { name: "导航" });
  await expect(menu.getByRole("navigation", { name: "课程目录" })).toBeVisible();
  await expect(menu.getByRole("link", { name: "1.1 准备开始" })).toBeVisible();
  await menu.getByRole("button", { name: "关闭导航" }).click();
  await expect(menu).toBeHidden();
  await expect(toc(page).getByRole("link", { name: "1.1 准备开始" })).toBeHidden();
  expect(reading.visitCalls.length).toBe(1);
});

async function expectSectionMaterialReferences(page, reading) {
  const image = page.locator(`[data-reference-id="${imageReferenceId}"] img`);
  await expect(image).toHaveAttribute(
    "src",
    new RegExp(
      `/api/v1/courses/${READING_IDS.courseId}/sections/${READING_IDS.sections.concept}/references/${imageReferenceId}/open\\?contentId=${READING_IDS.contentId}&visitId=`,
      "u",
    ),
  );
  await expect
    .poll(
      () =>
        reading.materialOpenRequests.filter((row) => row.referenceId === imageReferenceId).length,
    )
    .toBe(1);
  const firstOpen = reading.materialOpenRequests.find(
    (row) => row.referenceId === imageReferenceId,
  );
  expect(firstOpen.courseId).toBe(READING_IDS.courseId);
  expect(firstOpen.sectionId).toBe(READING_IDS.sections.concept);
  expect(firstOpen.contentId).toBe(READING_IDS.contentId);
  expect(firstOpen.versionId).toBe(READING_IDS.materialVersions.image);
  expect(firstOpen.visitId).toMatch(/^[a-f0-9-]{36}$/u);

  await expect(
    page.locator(`[data-reference-id="${downloadReferenceId}"] .reading-reference-label`),
  ).toHaveText("模拟观测数据");
  const download = page.getByRole("link", { name: "打开资料（下载）" });
  await expect(download).not.toHaveAttribute("target", "_blank");
  await expect(download).toHaveAttribute(
    "href",
    new RegExp(
      `/api/v1/courses/${READING_IDS.courseId}/sections/${READING_IDS.sections.concept}/references/${downloadReferenceId}/open\\?contentId=${READING_IDS.contentId}&visitId=`,
      "u",
    ),
  );
  expect(reading.materialOpenRequests.some((row) => row.referenceId === downloadReferenceId)).toBe(
    false,
  );
}

test("下载资料使用服务端中文文件名并保留当前阅读页", async ({ page }) => {
  await startReading(page);
  await page.goto(sectionPath(READING_IDS.sections.concept));
  const download = page.getByRole("link", { name: "打开资料（下载）" });
  await expect(download).toBeVisible();
  const initial = page.url();
  const count = page.context().pages().length;
  await page.route("**/references/" + downloadReferenceId + "/open?*", (route) =>
    route.fulfill({
      headers: {
        "Content-Disposition":
          "attachment; filename*=UTF-8\x27\x27" + encodeURIComponent("课程练习.zip"),
      },
      contentType: "application/zip",
      body: "fixture",
    }),
  );
  const [file] = await Promise.all([
    page.waitForEvent("download", { timeout: 5000 }),
    download.click(),
  ]);
  expect(file.suggestedFilename()).toBe("课程练习.zip");
  expect(page.context().pages()).toHaveLength(count);
  expect(page.url()).toBe(initial);
});
test("a section opens directly and moves to the next and previous section", async ({ page }) => {
  const { reading } = await startReading(page);
  await page.goto(sectionPath(READING_IDS.sections.concept));

  await expect(page.getByRole("heading", { name: "1.2 第一个概念", level: 1 })).toBeVisible();
  await expect(page.getByText("第一个概念：预取只读取与当前节相邻的正文。")).toBeVisible();
  await expect(page.locator(".reading-section-chapter")).toHaveText("第 1 章 基础");
  await expect(page.locator(".reading-hero img")).toHaveAttribute(
    "src",
    `/api/v1/public/course-covers/${READING_IDS.courseId}`,
  );
  await expect(page.getByRole("button", { name: "刷新版本" })).toHaveCount(0);
  await expect(page.locator(".reading-section-head .reading-hero")).toBeVisible();
  await expect(toc(page).getByRole("link", { name: "数据结构示例课" })).toHaveAttribute(
    "href",
    coursePath,
  );
  await expect(page.locator(".reading-toc-sticky")).toHaveCSS("position", "sticky");
  await expect(page.locator(".reading-section-head h1")).toHaveText("1.2 第一个概念");
  await expect(
    page.locator(".reading-section > .reading-section-body .reading-markdown"),
  ).toBeVisible();
  expect(
    await page.evaluate(() => {
      const tocTop = document.querySelector(".reading-toc")?.getBoundingClientRect().top ?? NaN;
      const bodyTop =
        document.querySelector(".reading-section-body")?.getBoundingClientRect().top ?? NaN;
      return Math.round(tocTop) === Math.round(bodyTop);
    }),
  ).toBe(true);
  await expect(toc(page).getByRole("link", { name: "1.2 第一个概念" })).toHaveAttribute(
    "aria-current",
    "page",
  );
  await expect.poll(() => reading.visitsFor(READING_IDS.sections.concept).length).toBe(1);

  // Markdown is rendered safely and controlled material blocks open through the formal route.
  await expect(page.getByRole("heading", { name: "概念说明", level: 2 })).toBeVisible();
  await expect(page.getByRole("listitem").filter({ hasText: "要点一" })).toBeVisible();
  const safeLink = page.getByRole("link", { name: "课程链接" });
  await expect(safeLink).toHaveAttribute("href", "https://example.test/lesson");
  await expect(safeLink).toHaveAttribute("target", "_blank");
  await expect(safeLink).toHaveAttribute("rel", "noopener noreferrer nofollow");
  await expect(page.locator('a[href^="javascript:"]')).toHaveCount(0);
  await expect(page.locator("#raw-html")).toHaveCount(0);
  await expect(page.locator('img[src*="remote.png"]')).toHaveCount(0);
  await expect(page.locator("pre")).toContainText(
    '::material{ref="eeeeeeee-eeee-4eee-8eee-000000000001"}',
  );

  await expectSectionMaterialReferences(page, reading);

  await page.getByRole("link", { name: /下一节：2\.1 跨章进阶/u }).click();
  await expect(page).toHaveURL(new RegExp(`/sections/${READING_IDS.sections.advanced}$`, "u"));
  await expect(page.getByRole("heading", { name: "2.1 跨章进阶", level: 1 })).toBeVisible();
  await expect(page.getByText("跨章进阶：本章第一节与上一章末节相邻。")).toBeVisible();
  await expect.poll(() => reading.visitsFor(READING_IDS.sections.advanced).length).toBe(1);

  await page.getByRole("link", { name: /上一节：1\.2 第一个概念/u }).click();
  await expect(page).toHaveURL(new RegExp(`/sections/${READING_IDS.sections.concept}$`, "u"));
  await expect(page.getByRole("heading", { name: "1.2 第一个概念", level: 1 })).toBeVisible();
  // The returning visit is a new open: a second confirmation, but one report for that open.
  await expect.poll(() => reading.visitsFor(READING_IDS.sections.concept).length).toBe(2);
  const conceptVisits = reading.visitsFor(READING_IDS.sections.concept);
  expect(new Set(conceptVisits.map(({ visitId }) => visitId)).size).toBe(2);
  await expect
    .poll(
      () =>
        reading.materialOpenRequests.filter((row) => row.referenceId === imageReferenceId).length,
    )
    .toBe(2);
  const conceptOpens = reading.materialOpenRequests.filter(
    (row) => row.referenceId === imageReferenceId,
  );
  expect(new Set(conceptOpens.map(({ visitId }) => visitId)).size).toBe(2);

  await page.setViewportSize({ width: 390, height: 844 });
  await expect(toc(page).getByRole("link", { name: "1.2 第一个概念" })).toBeHidden();
  await page.getByRole("button", { name: "打开导航" }).click();
  const menu = page.getByRole("dialog", { name: "导航" });
  await expect(toc(page).getByRole("link", { name: "1.2 第一个概念" })).toHaveAttribute(
    "aria-current",
    "page",
  );
  await menu.getByRole("link", { name: "2.1 跨章进阶" }).click();
  await expect(page).toHaveURL(new RegExp(`/sections/${READING_IDS.sections.advanced}$`, "u"));
  await expect(menu).toBeHidden();
  await expect(page.getByRole("heading", { name: "2.1 跨章进阶", level: 1 })).toBeVisible();
});

test("a PDF reference embeds inline instead of showing an open row", async ({ page }) => {
  const { reading } = await startReading(page);
  await page.goto(sectionPath(READING_IDS.sections.start));

  await expect(page.getByRole("heading", { name: "1.1 准备开始", level: 1 })).toBeVisible();
  const pdfReferenceId = "eeeeeeee-eeee-4eee-8eee-000000000001";
  const reference = page.locator(`[data-reference-id="${pdfReferenceId}"]`);
  const frame = reference.locator("iframe.reading-reference-frame");
  await expect(frame).toBeVisible();
  await expect(frame).toHaveAttribute(
    "src",
    new RegExp(
      `/api/v1/courses/${READING_IDS.courseId}/sections/${READING_IDS.sections.start}/references/${pdfReferenceId}/open\\?contentId=${READING_IDS.contentId}&visitId=`,
      "u",
    ),
  );
  await expect(frame).toHaveAttribute("title", "资料 PDF：PDF");
  await expect(reference).toHaveAttribute("data-reference-state", "ready");
  await expect(reference.getByRole("link")).toHaveCount(0);
  await expect(
    reference.getByRole("button", { name: "就本资料提问" }).locator("svg"),
  ).toBeVisible();
  await expect(
    reference.getByRole("button", { name: "反馈资料内容" }).locator("svg"),
  ).toBeVisible();
  await expect(reference.locator(".reading-reference-label")).toHaveCount(0);
  await expect(page.getByRole("link", { name: /打开资料（PDF）/u })).toHaveCount(0);
  await expect
    .poll(
      () => reading.materialOpenRequests.filter((row) => row.referenceId === pdfReferenceId).length,
    )
    .toBe(1);
  await expect.poll(() => reading.visitsFor(READING_IDS.sections.start).length).toBe(1);
});

test("material opening denial is explained and retry keeps the same visit id", async ({ page }) => {
  const account = createAccountDouble();
  const reading = createReadingDouble();
  reading.failMaterial({
    status: 403,
    code: "MATERIAL_OFF_SHELF",
    message: "资料已撤下。",
  });
  await account.attach(page);
  await reading.attach(page);
  await signIn(page);
  await page.goto(sectionPath(READING_IDS.sections.concept));

  const denial = page.locator(`[data-reference-id="${imageReferenceId}"]`);
  await expect(denial).toContainText("资料暂时无法打开");
  const first = reading.materialOpenRequests.find((row) => row.referenceId === imageReferenceId);
  expect(first).toBeDefined();

  reading.failMaterial(null);
  await denial.getByRole("button", { name: "重试" }).click();
  await expect
    .poll(
      () =>
        reading.materialOpenRequests.filter((row) => row.referenceId === imageReferenceId).length,
    )
    .toBe(2);
  const retry = reading.materialOpenRequests.filter(
    (row) => row.referenceId === imageReferenceId,
  )[1];
  expect(retry.visitId).toBe(first.visitId);
  await expect(page.locator(`[data-reference-id="${imageReferenceId}"] img`)).toBeVisible();
});

test("the course metadata correction submits once with an idempotency key", async ({ page }) => {
  const { reading } = await startReading(page);
  await page.goto(coursePath);
  await expect(page.getByRole("heading", { name: "数据结构示例课", level: 1 })).toBeVisible();

  await page.getByRole("button", { name: "反馈课程信息" }).click();
  const form = page.getByRole("region", { name: "反馈课程信息" });
  await expect(form).toBeVisible();
  await form.getByRole("button", { name: "提交反馈" }).click();
  await expect(form.getByRole("alert")).toContainText("请填写 1—2000 字的说明。");
  expect(reading.feedbackCalls.length).toBe(0);

  await form.getByLabel("反馈说明").fill("课程简介与第一章标题不一致。");
  await form.getByRole("button", { name: "提交反馈" }).click();
  await expect(form.getByRole("status")).toContainText("可在我的反馈中查看");
  await expect(form.getByRole("status")).toContainText("99999999-9999-4999-8999-000000000001");

  expect(reading.feedbackCalls.length).toBe(1);
  const [{ body, idempotencyKey }] = reading.feedbackCalls;
  expect(idempotencyKey).toMatch(/^[a-f0-9-]{36}$/u);
  expect(body).toMatchObject({
    targetType: "course",
    type: "course_metadata",
    targetId: READING_IDS.courseId,
    contentId: READING_IDS.contentId,
    description: "课程简介与第一章标题不一致。",
  });
});

test("the section correction submits and shows readable failures", async ({ page }) => {
  const { reading } = await startReading(page);
  await page.goto(sectionPath(READING_IDS.sections.concept));
  await expect(page.getByRole("heading", { name: "1.2 第一个概念", level: 1 })).toBeVisible();

  reading.failFeedback({
    status: 503,
    code: "FEEDBACK_UNAVAILABLE",
    message: "反馈服务暂不可用。",
  });
  await page.getByRole("button", { name: "反馈本节内容" }).click();
  const form = page.getByRole("region", { name: "反馈本节内容" });
  await form.getByLabel("反馈说明").fill("正文第二段的引用与资料不一致。");
  await form.getByRole("button", { name: "提交反馈" }).click();
  await expect(form.getByRole("alert")).toContainText("反馈服务暂不可用，请稍后重试。");

  reading.state.feedbackFailure = {
    status: 409,
    code: "FEEDBACK_DUPLICATE",
    message: "相同反馈已提交。",
  };
  await form.getByRole("button", { name: "提交反馈" }).click();
  await expect(form.getByRole("alert")).toContainText("相同反馈已提交，请在我的反馈中查看。");

  reading.state.feedbackFailure = null;
  await form.getByRole("button", { name: "提交反馈" }).click();
  await expect(form.getByRole("status")).toContainText("可在我的反馈中查看");
  const body = reading.feedbackCalls.at(-1).body;
  expect(body).toMatchObject({
    targetType: "section",
    type: "section_content",
    targetId: READING_IDS.sections.concept,
    courseId: READING_IDS.courseId,
    contentId: READING_IDS.contentId,
  });
  // A retry of the same opened form reuses its idempotency key.
  const keys = new Set(reading.feedbackCalls.map(({ idempotencyKey }) => idempotencyKey));
  expect(keys.size).toBe(1);
});

test("a formal material reference submits material_content for its exact accessed version", async ({
  page,
}) => {
  const { reading } = await startReading(page);
  await page.goto(sectionPath(READING_IDS.sections.concept));
  await expect(page.getByRole("heading", { name: "1.2 第一个概念", level: 1 })).toBeVisible();
  const card = page.locator(`[data-reference-id="${imageReferenceId}"]`);
  await card.getByRole("button", { name: "反馈资料内容" }).click();
  const form = page.getByRole("region", { name: "反馈资料内容" });
  await form.getByLabel("反馈说明").fill("示意图标注与正文不一致。");

  reading.failFeedback({
    status: 409,
    code: "FEEDBACK_ALREADY_SUBMITTED",
    message: "相同反馈已提交。",
  });
  await form.getByRole("button", { name: "提交反馈" }).click();
  await expect(form.getByRole("alert")).toContainText("相同反馈已提交，请在我的反馈中查看。");

  reading.failFeedback(null);
  await form.getByRole("button", { name: "提交反馈" }).click();
  await expect(form.getByRole("status")).toContainText("可在我的反馈中查看");
  await expect(form.getByRole("link", { name: "查看反馈详情" })).toHaveAttribute(
    "href",
    "/feedback/99999999-9999-4999-8999-000000000001",
  );
  expect(reading.feedbackCalls.length).toBe(2);
  expect(new Set(reading.feedbackCalls.map(({ idempotencyKey }) => idempotencyKey)).size).toBe(1);
  for (const { body } of reading.feedbackCalls) {
    expect(body).toEqual({
      targetType: "material",
      type: "material_content",
      targetId: READING_IDS.materialVersions.image,
      materialOpenVisitId: expect.any(String),
      description: "示意图标注与正文不一致。",
    });
  }
});

test("material feedback follows the current version and stays hidden without one", async ({
  page,
}) => {
  const { reading } = await startReading(page);
  const replacementVersion = "99999999-9999-4999-8999-000000000099";
  reading.setReferenceVersion(imageReferenceId, replacementVersion);
  reading.setReferenceVersion(downloadReferenceId, null);
  await page.goto(sectionPath(READING_IDS.sections.concept));
  await expect(page.getByRole("heading", { name: "1.2 第一个概念", level: 1 })).toBeVisible();

  const downloadCard = page.locator(`[data-reference-id="${downloadReferenceId}"]`);
  await expect(downloadCard.getByRole("link", { name: "打开资料（下载）" })).toBeVisible();
  await expect(downloadCard.getByRole("button")).toHaveCount(0);
  const imageCard = page.locator(`[data-reference-id="${imageReferenceId}"]`);
  await imageCard.getByRole("button", { name: "反馈资料内容" }).click();
  const form = page.getByRole("region", { name: "反馈资料内容" });
  await form.getByLabel("反馈说明").fill("新版示意图需要核对。");
  reading.setReferenceVersion(imageReferenceId, READING_IDS.materialVersions.image);
  await form.getByRole("button", { name: "提交反馈" }).click();
  await expect(form.getByRole("status")).toContainText("可在我的反馈中查看");
  expect(reading.feedbackCalls.at(-1).body).toEqual({
    targetType: "material",
    type: "material_content",
    targetId: replacementVersion,
    materialOpenVisitId: expect.any(String),
    description: "新版示意图需要核对。",
  });
});

test("课程和小节标题旁的提问入口保留范围，章反馈独立提交", async ({ page }) => {
  const { reading } = await startReading(page);
  await page.goto(coursePath);
  const row = page.locator(".reading-section-head .reading-actions");
  const courseAsk = row.getByRole("link", { name: "就本课程提问" });
  await expect(courseAsk).toHaveAttribute("href", `/qa?courseId=${READING_IDS.courseId}`);
  await expect(courseAsk.locator("svg")).toBeVisible();
  await expect(row.getByRole("button", { name: "反馈课程信息" }).locator("svg")).toBeVisible();
  await page.getByRole("link", { name: "开始学习" }).click();
  const sectionAsk = row.getByRole("link", { name: "就本节提问" });
  await expect(sectionAsk).toHaveAttribute(
    "href",
    `/qa?courseId=${READING_IDS.courseId}&sectionId=${READING_IDS.sections.start}`,
  );
  await sectionAsk.hover();
  expect(await sectionAsk.evaluate((el) => getComputedStyle(el, "::after").content)).toContain(
    "就本节提问",
  );
  await expect(row.getByRole("button", { name: "反馈本节内容" })).toBeVisible();
  const chapter = page
    .locator(".reading-section-chapter")
    .getByRole("button", { name: "反馈本章信息" });
  await chapter.click();
  const dialog = page.getByRole("dialog", { name: "反馈本章信息" });
  await expect(dialog.getByLabel("反馈说明")).toBeFocused();
  await dialog.getByLabel("反馈说明").fill("核对本章标题");
  await dialog.getByRole("button", { name: "提交反馈" }).click();
  await expect(dialog.getByRole("status")).toContainText("已提交反馈");
  expect(reading.feedbackCalls.at(-1).body).toMatchObject({
    targetType: "chapter",
    targetId: READING_IDS.chapters.first,
    courseId: READING_IDS.courseId,
    contentId: READING_IDS.contentId,
  });
  await dialog.getByRole("button", { name: "关闭" }).click();
  await expect(chapter).toBeFocused();
});

test("窄屏资料操作在图片下方，关闭反馈回到原处并可就当前版本提问", async ({ page }) => {
  await page.setViewportSize({ width: 320, height: 640 });
  await startReading(page);
  await page.goto(sectionPath(READING_IDS.sections.concept));
  const card = page.locator(`[data-reference-id="${imageReferenceId}"]`);
  const ask = card.getByRole("button", { name: "就本资料提问" });
  const feedback = card.getByRole("button", { name: "反馈资料内容" });
  await feedback.scrollIntoViewIfNeeded();
  const image = await card.locator("img").boundingBox();
  const icon = await ask.boundingBox();
  expect(icon.y).toBeGreaterThanOrEqual(image.y + image.height);
  expect((await feedback.boundingBox()).y).toBe(icon.y);
  const y = await page.evaluate(() => window.scrollY);
  await feedback.click();
  await expect(page.getByRole("dialog", { name: "反馈资料内容" })).toBeInViewport();
  await page.keyboard.press("Escape");
  await expect(feedback).toBeFocused();
  expect(await page.evaluate(() => window.scrollY)).toBe(y);
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBe(320);
  await page.route("**/qa?**", (route) => route.fulfill({ body: "QA", contentType: "text/html" }));
  await ask.click();
  await expect(page).toHaveURL(
    `/qa?courseId=${READING_IDS.courseId}&sectionId=${READING_IDS.sections.concept}&materialVersionId=${READING_IDS.materialVersions.image}`,
  );
});

test("课程公共和课程全部各自分页，切换范围或类型后回到第一页", async ({ page }) => {
  const { reading } = await startReading(page);
  reading.state.bindings = courseBindings();
  await page.goto(coursePath);
  const list = page.getByRole("region", { name: "课程资料" });
  const home = page.getByRole("tab", { name: "课程主页" });
  const materials = page.getByRole("tab", { name: "课程资料" });
  await expect(home).toHaveAttribute("aria-selected", "true");
  await expect(list).toBeHidden();
  await materials.click();
  await expect(page.getByRole("tabpanel", { name: "课程主页" })).toBeHidden();
  await expect(list.getByRole("listitem")).toHaveCount(5);
  const link = list.getByRole("link", { name: "课程学习指南" });
  await expect(link).toHaveAttribute("href", /source=COURSE_PAGE.*courseId=.*visitId=.*versionId=/);
  await list.getByRole("button", { name: "下一页" }).click();
  await expect(list.getByRole("listitem")).toHaveCount(1);
  await expect(list).toContainText("期末复习提纲");
  await materials.press("ArrowLeft");
  await expect(list).toBeHidden();
  await home.press("ArrowRight");
  await expect(list).toContainText("期末复习提纲");
  await list.getByRole("button", { name: "课程全部" }).click();
  await expect(link).toBeVisible();
  await list.getByRole("button", { name: "下一页" }).click();
  await expect(list.getByRole("listitem")).toHaveCount(3);
  await expect(list).toContainText("树的遍历示意图");
  await list.getByLabel("资料类型").selectOption("image/png");
  await expect(list.getByRole("listitem")).toHaveCount(2);
  await expect(list.getByRole("button", { name: "下一页" })).toHaveCount(0);
  await list
    .getByRole("listitem")
    .filter({ hasText: "树的遍历示意图" })
    .getByRole("button", { name: "就本资料提问" })
    .click();
  await expect(page).toHaveURL(/\/qa\?/);
  const params = new URL(page.url()).searchParams;
  expect(params.get("courseId")).toBe(READING_IDS.courseId);
  expect(params.get("sectionId")).toBeNull();
  expect(params.get("materialVersionId")).toBe(courseBindings()[7].materialVersionId);
  await expect(page.locator(".qa-welcome h2")).toHaveText("树的遍历示意图");
  await expect(page.locator(".qa-retrieval-scope")).toContainText("本课程全部资料与章节正文");
});
