import { expect, test } from "@playwright/test";
import { createAccountDouble } from "./support/fake-account-api.mjs";
import { READING_IDS, createReadingDouble } from "./support/fake-reading-api.mjs";

const coursePath = `/courses/${READING_IDS.courseId}`;
const sectionPath = (sectionId) => `${coursePath}/sections/${sectionId}`;
const toc = (page) => page.getByRole("navigation", { name: "课程目录" });
const article = (page) => page.locator("[data-reading-state]");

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
  await signIn(page);
  return { account, reading };
}

/** Waits until the prefetch requests were sent and their bodies stored. */
async function settlePrefetch(page, reading, expected) {
  await expect.poll(() => reading.prefetchRequests.length).toBe(expected);
  await page.waitForLoadState("networkidle");
}

test("course home renders the outline and intro, and the narrow outline is a drawer", async ({
  page,
}) => {
  const { reading } = await startReading(page);
  await page.goto(coursePath);

  await expect(page.getByRole("heading", { name: "数据结构示例课", level: 1 })).toBeVisible();
  await expect(page.getByText("本课程用于验证课程阅读、预取与纠错入口。")).toBeVisible();
  await expect(toc(page).getByRole("link", { name: "1.1 准备开始" })).toBeVisible();
  await expect(toc(page).getByRole("link", { name: "2.2 附录" })).toBeVisible();
  await expect(page.getByRole("link", { name: "开始学习" })).toBeVisible();
  await expect(page.getByText("从「1.1 准备开始」开始。")).toBeVisible();

  // The course home confirms the course only; a section confirmation belongs to the section route.
  await expect.poll(() => reading.visitCalls.length).toBe(1);
  expect(reading.visitCalls[0].sectionId).toBeUndefined();
  expect(reading.visitCalls[0].contentId).toBe(READING_IDS.contentId);
  expect(reading.visitCalls[0].visitId).toMatch(/^[a-f0-9-]{36}$/u);

  await page.setViewportSize({ width: 390, height: 844 });
  await expect(toc(page).getByRole("link", { name: "1.1 准备开始" })).toBeHidden();
  await page.getByRole("button", { name: "展开课程目录" }).click();
  await expect(toc(page).getByRole("link", { name: "1.1 准备开始" })).toBeVisible();
  await page.getByRole("button", { name: "收起课程目录" }).click();
  await expect(toc(page).getByRole("link", { name: "1.1 准备开始" })).toBeHidden();
  expect(reading.visitCalls.length).toBe(1);
});

test("a section opens directly and moves to the next and previous section", async ({ page }) => {
  const { reading } = await startReading(page);
  await page.goto(sectionPath(READING_IDS.sections.concept));

  await expect(page.getByRole("heading", { name: "1.2 第一个概念", level: 1 })).toBeVisible();
  await expect(page.getByText("第一个概念：预取只读取与当前节相邻的正文。")).toBeVisible();
  await expect(page.locator(".reading-section-chapter")).toHaveText("第 1 章 基础");
  await expect(toc(page).getByRole("link", { name: "1.2 第一个概念" })).toHaveAttribute(
    "aria-current",
    "page",
  );
  await expect.poll(() => reading.visitsFor(READING_IDS.sections.concept).length).toBe(1);

  // Reference entries are placeholders: a click explains that nothing can be opened yet.
  await page.getByRole("button", { name: "打开资料（图片）" }).click();
  await expect(page.getByText("资料加载中，暂不可用。")).toBeVisible();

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
});

test("prefetch reads only the two neighbours, decreasing maxBytes, without confirming visits", async ({
  page,
}) => {
  const { reading } = await startReading(page);
  await page.goto(sectionPath(READING_IDS.sections.concept));
  await expect(page.getByRole("heading", { name: "1.2 第一个概念", level: 1 })).toBeVisible();
  await settlePrefetch(page, reading, 2);

  const requests = reading.prefetchRequests;
  expect(requests.map(({ sectionId }) => sectionId)).toEqual([
    READING_IDS.sections.advanced,
    READING_IDS.sections.start,
  ]);
  expect(requests[0].maxBytes).toBe(262144);
  expect(requests[1].maxBytes).toBe(262144 - 60000);
  expect(requests.every(({ validateOnly }) => validateOnly === false)).toBe(true);
  expect(requests.every(({ contentId }) => contentId === undefined)).toBe(true);
  expect(
    reading.sectionRequests.some(({ sectionId }) => sectionId === READING_IDS.sections.appendix),
  ).toBe(false);

  // Prefetching never confirms a visit: only the rendered section reported.
  await expect.poll(() => reading.visitCalls.length).toBe(1);
  expect(reading.visitCalls[0].sectionId).toBe(READING_IDS.sections.concept);
});

test("a TOO_LARGE neighbour keeps the budget and is not cached", async ({ page }) => {
  const account = createAccountDouble();
  const reading = createReadingDouble({
    prefetchBytes: { [READING_IDS.sections.advanced]: 600000 },
  });
  await account.attach(page);
  await reading.attach(page);
  await signIn(page);
  await page.goto(sectionPath(READING_IDS.sections.concept));
  await settlePrefetch(page, reading, 2);

  const [forward, backward] = reading.prefetchRequests;
  expect(forward.sectionId).toBe(READING_IDS.sections.advanced);
  expect(forward.maxBytes).toBe(262144);
  // The rejected prefetch reports the required bytes; the budget keeps the unused bytes.
  expect(backward.sectionId).toBe(READING_IDS.sections.start);
  expect(backward.maxBytes).toBe(262144);

  await page.getByRole("link", { name: /下一节：2\.1 跨章进阶/u }).click();
  await expect(page.getByRole("heading", { name: "2.1 跨章进阶", level: 1 })).toBeVisible();
  await expect
    .poll(
      () =>
        reading.sectionRequests.filter(
          ({ sectionId, validateOnly }) =>
            sectionId === READING_IDS.sections.advanced && validateOnly,
        ).length,
    )
    .toBe(0);
});

test("a cached section is shown first and confirms only after the 204 revalidation", async ({
  page,
}) => {
  const { reading } = await startReading(page);
  await page.goto(sectionPath(READING_IDS.sections.concept));
  await expect(page.getByRole("heading", { name: "1.2 第一个概念", level: 1 })).toBeVisible();
  await expect.poll(() => reading.visitsFor(READING_IDS.sections.concept).length).toBe(1);

  // Leave and come back so the second open starts from the tab cache.
  await page.getByRole("link", { name: /下一节：2\.1 跨章进阶/u }).click();
  await expect(page.getByRole("heading", { name: "2.1 跨章进阶", level: 1 })).toBeVisible();
  const release = reading.holdValidation();
  await toc(page).getByRole("link", { name: "1.2 第一个概念" }).click();

  await expect(article(page)).toHaveAttribute("data-reading-state", "optimistic");
  await expect(page.getByText("第一个概念：预取只读取与当前节相邻的正文。")).toBeVisible();
  await expect(page.getByText("正在校验内容版本，资料暂不可用。")).toBeVisible();
  const validations = reading.sectionRequests.filter(
    ({ sectionId, validateOnly }) => sectionId === READING_IDS.sections.concept && validateOnly,
  );
  expect(validations.length).toBe(1);
  expect(validations[0].contentId).toBe(READING_IDS.contentId);
  expect(reading.visitsFor(READING_IDS.sections.concept).length).toBe(1);

  release();
  await expect(article(page)).toHaveAttribute("data-reading-state", "validated");
  await expect.poll(() => reading.visitsFor(READING_IDS.sections.concept).length).toBe(2);
});

test("a stale cached version is dropped and the outline plus section are read again", async ({
  page,
}) => {
  const { reading } = await startReading(page);
  await page.goto(sectionPath(READING_IDS.sections.concept));
  await expect(page.getByRole("heading", { name: "1.2 第一个概念", level: 1 })).toBeVisible();
  await page.getByRole("link", { name: /下一节：2\.1 跨章进阶/u }).click();
  await expect(page.getByRole("heading", { name: "2.1 跨章进阶", level: 1 })).toBeVisible();

  reading.bumpVersion();
  const tocCallsBefore = reading.tocCalls;
  await toc(page).getByRole("link", { name: "1.2 第一个概念" }).click();
  await expect(page.getByText("（第 2 版）")).toBeVisible();
  await expect(article(page)).not.toHaveAttribute("data-reading-state", "optimistic");
  await expect(page.getByText("（第 1 版）")).toHaveCount(0);
  await expect.poll(() => reading.tocCalls).toBeGreaterThan(tocCallsBefore);

  const conflict = reading.sectionRequests.find(
    ({ sectionId, validateOnly, contentId }) =>
      sectionId === READING_IDS.sections.concept &&
      validateOnly &&
      contentId === READING_IDS.contentId,
  );
  expect(conflict).toBeDefined();
  await expect.poll(() => reading.visitsFor(READING_IDS.sections.concept).length).toBe(2);
  expect(reading.visitsFor(READING_IDS.sections.concept)[1].contentId).toBe(
    READING_IDS.nextContentId,
  );
});

test("a 404 on revalidation drops the section and offers the course outline", async ({ page }) => {
  const { reading } = await startReading(page);
  await page.goto(sectionPath(READING_IDS.sections.concept));
  await expect(page.getByRole("heading", { name: "1.2 第一个概念", level: 1 })).toBeVisible();
  await page.getByRole("link", { name: /下一节：2\.1 跨章进阶/u }).click();
  await expect(page.getByRole("heading", { name: "2.1 跨章进阶", level: 1 })).toBeVisible();

  reading.setValidateOutcome("404");
  const visitsBefore = reading.visitsFor(READING_IDS.sections.concept).length;
  await toc(page).getByRole("link", { name: "1.2 第一个概念" }).click();

  await expect(page.getByRole("heading", { name: "本节已下线" })).toBeVisible();
  await expect(page.getByText("本节不再可读，已退回课程目录。")).toBeVisible();
  await expect(page.getByText("第一个概念：预取只读取与当前节相邻的正文。")).toHaveCount(0);
  expect(reading.visitsFor(READING_IDS.sections.concept).length).toBe(visitsBefore);

  await page.getByRole("link", { name: "返回课程目录" }).click();
  await expect(page).toHaveURL(new RegExp(`${coursePath}$`, "u"));
  await expect(page.getByRole("heading", { name: "数据结构示例课", level: 1 })).toBeVisible();
});

test("an offline course drops the cached section and returns to the outline", async ({ page }) => {
  const { reading } = await startReading(page);
  await page.goto(sectionPath(READING_IDS.sections.concept));
  await expect(page.getByRole("heading", { name: "1.2 第一个概念", level: 1 })).toBeVisible();
  await page.getByRole("link", { name: /下一节：2\.1 跨章进阶/u }).click();
  await expect(page.getByRole("heading", { name: "2.1 跨章进阶", level: 1 })).toBeVisible();

  reading.setCourseOnline(false);
  const visitsBefore = reading.visitsFor(READING_IDS.sections.concept).length;
  await toc(page).getByRole("link", { name: "1.2 第一个概念" }).click();
  await expect(page.getByRole("heading", { name: "本节已下线" })).toBeVisible();
  await expect(page.getByText("第一个概念：预取只读取与当前节相邻的正文。")).toHaveCount(0);
  expect(reading.visitsFor(READING_IDS.sections.concept).length).toBe(visitsBefore);
});

test("a rejected confirmation stays visible and reuses the same visit id", async ({ page }) => {
  const account = createAccountDouble();
  const reading = createReadingDouble();
  await account.attach(page);
  await reading.attach(page);
  reading.failVisit({
    status: 409,
    code: "LEARNING_VISIT_CONFLICT",
    message: "同一访问编号对应不同内容。",
  });
  await signIn(page);
  await page.goto(sectionPath(READING_IDS.sections.concept));

  const notice = page.getByRole("alert");
  await expect(notice).toContainText("访问确认未通过：内容版本已更新，请刷新版本后重试。");
  const firstVisitId = reading.visitCalls[0].visitId;
  await notice.getByRole("button", { name: "重试" }).click();
  await expect.poll(() => reading.visitCalls.length).toBe(2);
  expect(reading.visitCalls[1].visitId).toBe(firstVisitId);
});

test("a failed outline does not block the section body", async ({ page }) => {
  const account = createAccountDouble();
  const reading = createReadingDouble();
  await account.attach(page);
  await reading.attach(page);
  reading.failToc({
    status: 503,
    code: "DEPENDENCY_UNAVAILABLE",
    message: "目录服务暂不可用。",
  });
  await signIn(page);
  await page.goto(sectionPath(READING_IDS.sections.concept));

  await expect(page.getByRole("heading", { name: "1.2 第一个概念", level: 1 })).toBeVisible();
  await expect(page.getByText("第一个概念：预取只读取与当前节相邻的正文。")).toBeVisible();
  await expect(article(page)).toHaveAttribute("data-reading-state", "direct");
  await expect(page.getByText("课程目录加载失败。")).toBeVisible();
  await expect(page.getByRole("button", { name: "重试" })).toBeVisible();
  await expect.poll(() => reading.visitsFor(READING_IDS.sections.concept).length).toBe(1);
});

test("an expired session on revalidation returns to the sign-in page", async ({ page }) => {
  const { account, reading } = await startReading(page);
  await page.goto(sectionPath(READING_IDS.sections.concept));
  await expect(page.getByRole("heading", { name: "1.2 第一个概念", level: 1 })).toBeVisible();
  await page.getByRole("link", { name: /下一节：2\.1 跨章进阶/u }).click();
  await expect(page.getByRole("heading", { name: "2.1 跨章进阶", level: 1 })).toBeVisible();

  reading.setValidateOutcome("401");
  account.state.signedInEmail = null;
  await toc(page).getByRole("link", { name: "1.2 第一个概念" }).click();
  await expect(page).toHaveURL(/\/login\?redirect=/u);
  await expect(page.getByLabel("邮箱")).toBeVisible();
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
