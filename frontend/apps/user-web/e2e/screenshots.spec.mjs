import { mkdirSync, readFileSync, rmSync } from "node:fs";
import { resolve } from "node:path";
import { expect, test } from "@playwright/test";
import { createAccountDouble } from "./support/fake-account-api.mjs";
import { createCourseAuthoringDouble } from "./support/course-authoring-api.mjs";
import {
  cataloguePages,
  course,
  createDiscoveryDouble,
  pagedCatalogue,
  pagedKeyword,
} from "./support/fake-discovery-api.mjs";
import { accountMenuTrigger, openAccountMenu } from "./support/session.mjs";
import { createRecentLearningDouble } from "./support/fake-recent-learning.mjs";
import { READING_IDS, createReadingDouble } from "./support/fake-reading-api.mjs";

// Review evidence only: the PNG files stay in the git-ignored test-results directory.
const outputDirectory = resolve("test-results", "screens");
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

function renamedCatalogue(length, suffix) {
  return cataloguePages(length).map((item, index) => ({
    ...item,
    name: `${pagedKeyword}${suffix} ${index + 1}`,
  }));
}

async function signIn(page, email) {
  await page.goto("/login");
  await page.getByLabel("邮箱").fill(email);
  await page.getByLabel("密码").fill("mock-pass-1234");
  await page.getByRole("button", { name: "登录", exact: true }).click();
}

test.beforeAll(() => {
  rmSync(outputDirectory, { recursive: true, force: true });
});

test.beforeEach(async ({ page }) => {
  const discovery = createDiscoveryDouble();
  await discovery.attach(page);
});

test("captures the public entry and the sign-in states", async ({ page }) => {
  const account = createAccountDouble();
  await account.attach(page);

  await page.goto("/");
  await expect(page.getByRole("link", { name: "登录", exact: true })).toBeVisible();
  await capture(page, "01-home-anonymous");
  await capture(page, "02-home-anonymous-narrow", narrow);
  await page.getByRole("button", { name: "打开导航" }).click();
  const menu = page.getByRole("dialog", { name: "导航" });
  await menu.getByText("探索课程").click();
  await expect.poll(async () => (await menu.boundingBox())?.x).toBe(0);
  await capture(page, "19-mobile-navigation", narrow, false);
  await page.keyboard.press("Escape");
  await page.setViewportSize(desktop);
  await page.goto("/login");
  await expect(page.getByRole("button", { name: "登录", exact: true })).toBeEnabled();
  await capture(page, "03-sign-in");
  await capture(page, "04-sign-in-narrow", narrow);

  await page.setViewportSize(desktop);
  await page.getByLabel("邮箱").fill("student@example.test");
  await page.getByLabel("密码").fill("wrong-password-1");
  await page.getByRole("button", { name: "登录", exact: true }).click();
  await page.waitForSelector('[data-sonner-toast][data-type="error"]');
  await capture(page, "05-sign-in-invalid-credentials");
  await capture(page, "23-sign-in-narrow-invalid-credentials", narrow, false);
  await page.setViewportSize(desktop);

  await page.getByLabel("邮箱").fill("disabled@example.test");
  await page.getByLabel("密码").fill("mock-pass-1234");
  await page.getByRole("button", { name: "登录", exact: true }).click();
  await page.getByText("该账号已停用，无法登录。").waitFor();
  await capture(page, "06-sign-in-disabled");

  account.fail({
    signIn: {
      status: 429,
      code: "ACCOUNT_ENTRY_RATE_LIMITED",
      message: "尝试次数过多。",
      retryAfterSeconds: 7,
    },
  });
  await page.getByLabel("邮箱").fill("student@example.test");
  await page.getByRole("button", { name: "登录", exact: true }).click();
  await page.waitForSelector("text=请 7 秒后再试。");
  await capture(page, "07-sign-in-rate-limited");
});

test("captures the signed-in home and the account menu", async ({ page }) => {
  const account = createAccountDouble();
  await account.attach(page);
  await signIn(page, "student@example.test");
  await page.waitForURL(/\/dashboard$/);

  await page.goto("/");
  await expect(
    page.getByRole("main").getByRole("heading", { name: "学习空间", level: 1 }),
  ).toBeVisible();
  await capture(page, "08-home-signed-in");
  await capture(page, "20-dashboard-narrow", narrow);
  await page.setViewportSize(desktop);

  await openAccountMenu(page, "示例学生");
  await capture(page, "09-account-menu");
  await page.keyboard.press("Escape");

  await page.goto("/account");
  await expect(page.getByRole("heading", { name: "账号设置", level: 1 })).toBeVisible();
  await capture(page, "10-account-student");
  await capture(page, "21-account-student-narrow", narrow);

  await page.setViewportSize(narrow);
  await page.goto("/");
  await accountMenuTrigger(page, "示例学生").hover();
  await expect(page.locator(".account-popover")).toBeVisible();
  await capture(page, "11-account-menu-narrow", narrow);
});

test("captures personal learning records on desktop and mobile", async ({ page }) => {
  const account = createAccountDouble();
  account.signInAs("student@example.test");
  const learning = createRecentLearningDouble();
  const reading = createReadingDouble();
  await account.attach(page);
  await learning.attach(page);
  await reading.attach(page);
  const coverImage = readFileSync(
    resolve("../../../backend/maintenance/src/main/resources/demo/covers/course-cover-1.jpg"),
  );
  await page.route("**/api/v1/public/course-covers/**", (route) =>
    route.fulfill({ status: 200, contentType: "image/jpeg", body: coverImage }),
  );
  const release = learning.holdNext();
  await page.goto("/dashboard");
  const panel = page.getByRole("region", { name: "我的学习" });
  await expect(panel.getByRole("status")).toHaveText("正在读取学习记录…");
  await capture(page, "34-learning-records-loading");
  release();
  await expect(panel.getByRole("region", { name: "最近浏览" })).toBeVisible();
  await expect(panel.getByText("已浏览 2 / 4 节")).toBeVisible();
  const cover = panel.locator(".learning-course-cover:not(.learning-course-cover-empty)").first();
  await expect
    .poll(() => cover.evaluate((image) => image.complete && image.naturalWidth > 0))
    .toBe(true);
  await capture(page, "31-learning-records-desktop");
  await capture(page, "32-learning-records-mobile", narrow);
  await page.setViewportSize(desktop);
  await page.goto("/recent-browsing");
  await expect(page.getByRole("heading", { name: "最近浏览", level: 1 })).toBeVisible();
  await expect(page.getByRole("heading", { name: "近一周", level: 2 })).toBeVisible();
  await expect(page.getByRole("link", { name: "概念速查.pdf" })).toBeVisible();
  await capture(page, "37-recent-browsing-desktop");
  await capture(page, "38-recent-browsing-mobile", narrow);
  await page.setViewportSize(desktop);
  learning.state.coursesFailure = 503;
  learning.state.browsingFailure = 503;
  await page.goto("/dashboard");
  await expect(panel.getByRole("alert").first()).toContainText("学习记录暂不可用");
  await capture(page, "33-learning-records-unavailable", desktop);
  learning.state.coursesFailure = null;
  learning.state.browsingFailure = null;
  learning.state.courses = { items: [] };
  learning.state.browsing = { asOf: "2026-12-15T13:00:00Z", items: [], nextCursor: null };
  await page.reload();
  await expect(panel.getByText("暂无学习记录。")).toBeVisible();
  await capture(page, "35-learning-records-empty");
  learning.state.coursesFailure = 403;
  learning.state.browsingFailure = 403;
  await page.reload();
  await expect(panel.getByRole("alert").first()).toContainText("当前账号无权查看学习记录");
  await capture(page, "36-learning-records-forbidden");
});

test("captures the course reading and the section reading", async ({ page }) => {
  const account = createAccountDouble();
  const reading = createReadingDouble();
  await account.attach(page);
  await reading.attach(page);
  await signIn(page, "student@example.test");
  await page.waitForURL(/\/dashboard$/);

  const coursePath = `/courses/${READING_IDS.courseId}`;
  await page.goto(coursePath);
  await expect(page.getByRole("heading", { name: "数据结构示例课", level: 1 })).toBeVisible();
  await expect(page.getByRole("navigation", { name: "课程目录" })).toContainText("1.1 准备开始");
  await capture(page, "25-course-reading");
  await page.setViewportSize(narrow);
  await capture(page, "25-course-reading-narrow", narrow, false);
  await page.setViewportSize(desktop);

  await page.goto(`${coursePath}/sections/${READING_IDS.sections.start}`);
  await expect(page.getByRole("heading", { name: "1.1 准备开始", level: 1 })).toBeVisible();
  await expect(page.locator("iframe.reading-reference-frame")).toBeVisible();
  await capture(page, "26-section-reading-pdf");

  await page.goto(`${coursePath}/sections/${READING_IDS.sections.concept}`);
  await expect(page.getByRole("heading", { name: "1.2 第一个概念", level: 1 })).toBeVisible();
  await expect(page.getByText("（第 1 版）")).toBeVisible();
  await capture(page, "26-section-reading");

  await page.getByRole("button", { name: "反馈本节内容" }).click();
  await expect(page.getByRole("region", { name: "反馈本节内容" })).toBeVisible();
  await capture(page, "27-section-feedback");
  await page.getByRole("button", { name: "取消" }).click();

  await page.setViewportSize(narrow);
  await page.evaluate(() => window.scrollTo(0, 0));
  await capture(page, "28-section-reading-narrow-page", narrow, false);
  await page.getByRole("button", { name: "打开导航" }).click();
  await expect(
    page.getByRole("dialog", { name: "导航" }).getByRole("link", { name: "2.1 跨章进阶" }),
  ).toBeVisible();
  await capture(page, "28-section-reading-narrow", narrow, false);
});

test("captures optimistic blocked references and the usable validated reading", async ({
  page,
}) => {
  const account = createAccountDouble();
  const reading = createReadingDouble();
  await account.attach(page);
  await reading.attach(page);
  await signIn(page, "student@example.test");
  await page.waitForURL(/\/dashboard$/);

  const coursePath = `/courses/${READING_IDS.courseId}`;
  const conceptPath = `${coursePath}/sections/${READING_IDS.sections.concept}`;
  const imageReferenceId = "eeeeeeee-eeee-4eee-8eee-000000000002";
  const toc = page.getByRole("navigation", { name: "课程目录" });
  const article = page.locator("[data-reading-state]");
  const imageOpens = () =>
    reading.materialOpenRequests.filter((row) => row.referenceId === imageReferenceId);
  const validations = () =>
    reading.sectionRequests.filter(
      ({ sectionId, validateOnly }) => sectionId === READING_IDS.sections.concept && validateOnly,
    );

  await page.goto(conceptPath);
  await expect(page.getByRole("heading", { name: "1.2 第一个概念", level: 1 })).toBeVisible();
  await expect.poll(() => imageOpens().length).toBe(1);

  await page.getByRole("link", { name: /下一节：2\.1 跨章进阶/u }).click();
  await expect(page.getByRole("heading", { name: "2.1 跨章进阶", level: 1 })).toBeVisible();
  const release = reading.holdValidation();
  const opensBeforeValidation = reading.materialOpenRequests.length;
  const validationsBefore = validations().length;
  await toc.getByRole("link", { name: "1.2 第一个概念" }).click();

  await expect(article).toHaveAttribute("data-reading-state", "optimistic");
  await expect(page.getByText("正在校验内容版本，资料暂不可用。")).toBeVisible();
  await expect(article.locator('[data-reference-state="placeholder"]')).toHaveCount(2);
  await expect(
    article.locator(".reading-markdown img, .reading-markdown iframe, a.reading-reference-open"),
  ).toHaveCount(0);
  await expect.poll(() => validations().length).toBe(validationsBefore + 1);
  expect(validations().at(-1).contentId).toBe(READING_IDS.contentId);
  // Optimistic references are blocked placeholders; no material open request may start before 204.
  await expect.poll(() => reading.materialOpenRequests.length).toBe(opensBeforeValidation);
  expect(reading.materialOpenRequests.length).toBe(opensBeforeValidation);
  await capture(page, "29-section-revalidation-optimistic");
  expect(reading.materialOpenRequests.length).toBe(opensBeforeValidation);

  release();
  await expect(article).toHaveAttribute("data-reading-state", "validated");
  const image = article.locator(`[data-reference-id="${imageReferenceId}"] img`);
  await expect(image).toBeVisible();
  await expect
    .poll(() => image.evaluate((element) => element.complete && element.naturalWidth > 0))
    .toBe(true);
  await expect(article.locator(`[data-reference-id="${imageReferenceId}"] a`)).toHaveCount(0);
  await expect(article.getByRole("link", { name: "打开资料（下载）" })).toHaveAttribute(
    "href",
    /\/references\/eeeeeeee-eeee-4eee-8eee-000000000003\/open\?contentId=/u,
  );
  await expect.poll(() => imageOpens().length).toBe(2);
  expect(reading.materialOpenRequests.length).toBe(opensBeforeValidation + 1);
  await capture(page, "30-section-revalidation-validated");
});

test("captures teacher course cover editing", async ({ page }) => {
  const account = createAccountDouble();
  await account.attach(page);
  const courses = createCourseAuthoringDouble();
  await courses.attach(page);
  await signIn(page, "teacher@example.test");
  await page.waitForURL(/\/dashboard$/);

  await page.goto(`/teacher/courses/${courses.courseIds.draft}`);
  await expect(page.getByText("尚未设置课程封面")).toBeVisible();
  const cover = readFileSync(
    resolve("../../../backend/maintenance/src/main/resources/demo/covers/course-cover-0.jpg"),
  );
  await page.getByLabel("课程封面文件").setInputFiles({
    name: "course-cover-0.jpg",
    mimeType: "image/jpeg",
    buffer: cover,
  });
  await expect(page.getByText("课程封面已更新。")).toBeVisible();
  await expect(page.getByAltText("当前课程封面")).toBeVisible();
  await capture(page, "32-teacher-course-cover");
  await capture(page, "33-teacher-course-cover-narrow", narrow);
});

function setGroupedMaterialScenario(courses) {
  const [reused, joint, shared, occupied, unconfirmed] = courses.materials;
  courses.bindAllMaterials();
  courses.setMaterialStates([
    {
      materialId: reused.materialId,
      materialName: reused.fileName,
      targetVersionNo: 1,
      targetVersionStatus: "AVAILABLE",
      targetFileUploadState: "CONFIRMED",
      targetFileExtractionState: "READY",
      bindable: true,
      maintainedByActor: true,
      shared: false,
      waitingForTargetVersion: false,
    },
    {
      materialId: joint.materialId,
      materialName: joint.fileName,
      targetVersionNo: 2,
      targetVersionStatus: "EDITING",
      targetFileUploadState: "CONFIRMED",
      targetFileExtractionState: "READY",
      bindable: true,
      maintainedByActor: true,
      shared: false,
      waitingForTargetVersion: false,
    },
    {
      materialId: shared.materialId,
      materialName: shared.fileName,
      targetVersionNo: 2,
      targetVersionStatus: "PENDING_REVIEW",
      targetFileUploadState: "CONFIRMED",
      targetFileExtractionState: "WAITING",
      bindable: true,
      maintainedByActor: true,
      shared: true,
      waitingForTargetVersion: true,
    },
    {
      materialId: occupied.materialId,
      materialName: occupied.fileName,
      targetVersionNo: 2,
      targetVersionStatus: "PENDING_REVIEW",
      targetFileUploadState: "CONFIRMED",
      targetFileExtractionState: "READY",
      bindable: true,
      maintainedByActor: true,
      shared: false,
      waitingForTargetVersion: false,
    },
    {
      materialId: unconfirmed.materialId,
      materialName: unconfirmed.fileName,
      targetVersionNo: 1,
      targetVersionStatus: "EDITING",
      targetFileUploadState: "ISSUED",
      targetFileExtractionState: "WAITING",
      bindable: false,
      maintainedByActor: true,
      shared: false,
      waitingForTargetVersion: false,
    },
  ]);
}

test("captures teacher review material groups and blockers", async ({ page }) => {
  const account = createAccountDouble();
  await account.attach(page);
  const courses = createCourseAuthoringDouble();
  setGroupedMaterialScenario(courses);
  await courses.attach(page);
  await signIn(page, "teacher@example.test");
  await page.waitForURL(/\/dashboard$/);

  await page.goto(`/teacher/courses/${courses.courseIds.draft}`);
  await page.getByRole("tab", { name: "审核与发布" }).click();
  const review = page.locator('section[aria-label="随课程送审的资料版本"]');
  await expect(review.locator('section[aria-label="本次随课程送审"]')).toContainText(
    "课程讲义.pdf",
  );
  await expect(review.locator('section[aria-label="沿用已上线版本"]')).toContainText("示意图.png");
  await expect(review.locator('section[aria-label="暂不能随课程送审"]')).toContainText(
    "共享资料《练习数据.zip》第 2 版正在等待生效",
  );
  await expect(page.getByRole("button", { name: "提交联合审核" })).toBeDisabled();
  await capture(page, "35-teacher-review-material-groups");
  await capture(page, "35-teacher-review-material-groups-narrow", narrow);
});

test("captures public course cards with image covers", async ({ page }) => {
  const account = createAccountDouble();
  await account.attach(page);
  const cover = readFileSync(
    resolve("../../../backend/maintenance/src/main/resources/demo/covers/course-cover-1.jpg"),
  );
  const discovery = createDiscoveryDouble({
    catalogue: [
      {
        ...course(
          "00000000-0000-4000-8000-000000000101",
          "河岸步道的无障碍设计",
          "沿一条从校门到水岸的路线，辨识坡度、转角与遮阴造成的出行障碍。",
          { categoryId: "00000000-0000-4000-8000-000000001001", name: "计算机科学" },
          [],
          "2026-12-08T00:00:00Z",
          18,
        ),
        cover: "/api/v1/public/course-covers/00000000-0000-4000-8000-000000000101",
      },
    ],
  });
  await discovery.attach(page);
  await page.route("**/api/v1/public/course-covers/**", (route) =>
    route.fulfill({ status: 200, contentType: "image/jpeg", body: cover }),
  );
  await page.goto("/");
  const image = page.locator(".course-card-cover:not(.course-card-cover-empty)").first();
  await expect(image).toBeVisible();
  await expect
    .poll(() => image.evaluate((element) => element.complete && element.naturalWidth > 0))
    .toBe(true);
  await capture(page, "34-home-course-cover");
});

test("captures the teacher navigation and workspace", async ({ page }) => {
  const account = createAccountDouble();
  await account.attach(page);
  await signIn(page, "teacher@example.test");
  await page.waitForURL(/\/dashboard$/);

  await page.goto("/");
  await expect(
    page.getByRole("navigation", { name: "主导航" }).getByRole("link", { name: "教师工作区" }),
  ).toBeVisible();
  await capture(page, "12-home-teacher");

  await page.goto("/account");
  await expect(page.getByRole("heading", { name: "账号设置", level: 1 })).toBeVisible();
  await expect(page.getByText("已通过", { exact: true })).toBeVisible();
  await expect(page.getByRole("link", { name: "申请历史" })).toBeVisible();
  await capture(page, "13-account-teacher");
  await capture(page, "22-account-teacher-narrow", narrow);
  await page.setViewportSize(desktop);

  await page.goto("/teacher");
  await page.getByText("暂无可管理的课程。").waitFor();
  await capture(page, "14-teacher-workspace");
});

test("captures the pending identity and both identity failure surfaces", async ({
  context,
  page,
}) => {
  const account = createAccountDouble();
  await account.attach(page);

  account.signInAs("pending@example.test");
  await page.goto("/");
  await expect(page).toHaveURL(/\/dashboard$/);
  await expect(page.getByRole("heading", { name: "学习空间", level: 1 })).toBeVisible();
  await capture(page, "15-pending-dashboard");

  await page.goto("/account");
  await expect(page.getByRole("heading", { name: "教师资格" })).toBeVisible();
  await expect(page.getByText("审核中", { exact: true })).toBeVisible();
  await capture(page, "15-pending-account");

  await openAccountMenu(page, "示例待批教师");
  await expect(page.locator(".account-popover").getByText("教师资格审核中")).toBeVisible();
  await capture(page, "16-pending-menu");

  // A public page keeps its content and shows the failure as a body notice, not in the nav.
  await page.setViewportSize(desktop);
  account.fail({
    session: { status: 503, code: "AUTHENTICATION_UNAVAILABLE", message: "身份服务暂不可用。" },
  });
  await page.goto("/");
  const notice = page.getByRole("main").getByRole("alert");
  await expect(notice).toContainText("暂时无法确认登录状态");
  await expect(page.locator(".app-header")).not.toContainText("暂时无法确认登录状态");
  await capture(page, "17-public-identity-unavailable");
  await capture(page, "24-mobile-public-503", narrow, false);
  await page.setViewportSize(desktop);

  // A guarded page keeps only the single body retry after a cross-tab re-check fails.
  account.clearFailures();
  account.signInAs("student@example.test");
  await page.goto("/account");
  await page.getByRole("main").getByText("示例学生").waitFor();
  const other = await context.newPage();
  await account.attach(other);
  await other.goto("/");
  account.fail({
    session: { status: 503, code: "AUTHENTICATION_UNAVAILABLE", message: "身份服务暂不可用。" },
  });
  await other.evaluate(() => {
    const channel = new BroadcastChannel("p2-identity");
    channel.postMessage({ type: "signed-in", issuedAt: new Date().toISOString() });
    channel.close();
  });
  await page.getByRole("heading", { name: "无法确认登录状态" }).waitFor();
  await expect(page.getByRole("main")).not.toContainText("示例学生");
  await capture(page, "18-protected-identity-unavailable");
  await other.close();
});

test("captures discovery, explore results and failure states", async ({ page }) => {
  const account = createAccountDouble();
  const discovery = createDiscoveryDouble();
  await account.attach(page);
  await discovery.attach(page);

  await page.goto("/");
  await expect(page.getByRole("heading", { name: "发现课程" })).toBeVisible();
  await capture(page, "25-home-discovery");
  await capture(page, "25-home-discovery-narrow", narrow);
  await page.setViewportSize(desktop);

  await page.goto("/courses");
  await page.locator("#course-search-input").fill("图");
  await page.locator(".course-search-form").getByRole("button", { name: "搜索" }).click();
  await expect(page.locator(".course-card")).toHaveCount(1);
  await capture(page, "26-explore-results");
  await capture(page, "27-explore-results-narrow", narrow);

  await page.locator("#course-search-input").fill("无结果");
  await page.locator(".course-search-form").getByRole("button", { name: "搜索" }).click();
  await expect(page.getByText("没有找到符合条件的课程。")).toBeVisible();
  await page.setViewportSize(desktop);
  await capture(page, "28-explore-empty");

  discovery.failSearch();
  await page.locator("#course-search-input").fill("网络");
  await page.locator(".course-search-form").getByRole("button", { name: "搜索" }).click();
  await expect(page.getByRole("alert")).toContainText("暂时无法加载课程");
  await capture(page, "29-explore-failure");

  discovery.clearFailures();
  account.signInAs("student@example.test");
  await page.goto("/dashboard");
  await expect(page.getByRole("heading", { name: "学习空间" })).toBeVisible();
  await capture(page, "30-dashboard-discovery");
  await capture(page, "31-dashboard-discovery-narrow", narrow);
});

test("captures public tag recovery and authorized results", async ({ page }) => {
  const account = createAccountDouble();
  const discovery = createDiscoveryDouble();
  await account.attach(page);
  await discovery.attach(page);
  discovery.failTags();
  await page.goto("/courses");
  const alert = page.getByRole("alert");
  await expect(alert).toContainText("暂时无法加载标签");
  await expect(page.locator(".course-card")).toHaveCount(7);
  await capture(page, "32-tags-failure");
  discovery.clearFailures();
  await alert.getByRole("button", { name: "重试" }).click();
  await expect(page.getByRole("button", { name: "编译技术" })).toBeVisible();
  await capture(page, "33-tags-recovered");
  await page.getByRole("button", { name: "数据结构与算法" }).click();
  await expect(page).toHaveURL(/tagIds=/);
  await expect(page.locator(".course-card")).toHaveCount(2);
  await capture(page, "34-tags-selected-narrow", narrow);
  account.signInAs("student@example.test");
  await page.goto("/courses?keyword=" + encodeURIComponent("资料"));
  await expect(page.getByText("讲义中的关键段落").first()).toBeVisible();
  await capture(page, "35-material-results");
  await capture(page, "36-material-results-narrow", narrow);
});

test("captures selected Explore category and tags at both widths", async ({ page }) => {
  await createAccountDouble().attach(page);
  await createDiscoveryDouble().attach(page);
  await page.goto("/courses");
  await page.getByRole("button", { name: "计算机科学", exact: true }).click();
  await expect(page).toHaveURL(/category=/);
  await page.getByRole("button", { name: "数据结构与算法", exact: true }).click();
  await expect(page).toHaveURL(/tagIds=/);
  await expect(page.locator(".course-card").first()).toBeVisible();
  await capture(page, "37-explore-selected");
  await capture(page, "38-explore-selected-narrow", narrow);
});

test("captures a signed-in search before and after paging and a filter change", async ({
  page,
}) => {
  const account = createAccountDouble();
  account.signInAs("student@example.test");
  await account.attach(page);
  await createDiscoveryDouble({ catalogue: pagedCatalogue }).attach(page);

  await page.goto(`/courses?keyword=${encodeURIComponent(pagedKeyword)}`);
  await expect(page.locator(".course-card")).toHaveCount(12);
  await expect(page.locator(".search-summary")).toContainText("可翻 14 门课程");
  await capture(page, "39-search-signed-in-page-1");
  await page.getByRole("button", { name: "下一页" }).click();
  await expect(page.locator('.search-pagination [aria-current="page"]')).toHaveText("2");
  await capture(page, "40-search-signed-in-page-2");

  // A new filter starts at the first page.
  await page.locator(".filter-options").getByRole("button", { name: "数学基础" }).click();
  await expect(page.locator(".course-card")).toHaveCount(9);
  await expect(page.locator('.search-pagination [aria-current="page"]')).toHaveText("1");
  await capture(page, "41-search-filter-changed");
  await capture(page, "42-search-filter-changed-narrow", narrow);
});

test("captures five course page shortcuts", async ({ page }) => {
  const account = createAccountDouble();
  await account.attach(page);
  await createDiscoveryDouble({ catalogue: cataloguePages(65) }).attach(page);
  await page.goto(`/courses?keyword=${encodeURIComponent(pagedKeyword)}`);
  await page.getByRole("button", { name: "第 3 页" }).click();
  await expect(page.getByRole("button", { name: "第 5 页" })).toBeVisible();
  await expect(page.locator('.search-pagination [aria-current="page"]')).toHaveText("3");
  await capture(page, "43-course-pages");
  await capture(page, "44-course-pages-narrow", narrow);
});

for (const signedIn of [true, false]) {
  const visitor = signedIn ? "signed-in" : "anonymous";
  test(`captures the index version reset and an expired ranking for ${visitor}`, async ({
    page,
  }) => {
    const account = createAccountDouble();
    if (signedIn) account.signInAs("student@example.test");
    await account.attach(page);
    const discovery = createDiscoveryDouble({ catalogue: cataloguePages(65) });
    await discovery.attach(page);

    await page.goto(`/courses?keyword=${encodeURIComponent(pagedKeyword)}`);
    const cards = page.locator(".course-card");
    const currentPage = page.locator('.search-pagination [aria-current="page"]');
    const firstTitle = page.locator(".course-card-title").first();
    await expect(cards).toHaveCount(12);
    await page.getByRole("button", { name: "下一页" }).click();
    await expect(currentPage).toHaveText("2");

    // A stale page request returns page 1 of a new same-generation revision that another user
    // already cached. The page and its range follow that response without a second request.
    discovery.reindex(renamedCatalogue(30, "新版"), { warm: true });
    await page.getByRole("button", { name: "下一页" }).click();
    await expect(currentPage).toHaveText("1");
    await expect(page.locator(".search-summary")).toContainText("可翻 30 门课程");
    await expect(firstTitle).toHaveText("应用统计新版 1");
    await expect(page.getByText("搜索结果已更新，已返回第 1 页")).toBeVisible();
    await capture(page, `45-search-reindexed-page-1-${visitor}`);
    await capture(page, `45-search-reindexed-page-1-${visitor}-narrow`, narrow);

    await page.setViewportSize(desktop);
    await page.getByRole("button", { name: "下一页" }).click();
    await expect(currentPage).toHaveText("2");
    await expect(firstTitle).toHaveText("应用统计新版 13");
    await capture(page, `46-search-reindexed-page-2-${visitor}`);

    // An expired cache at the same version keeps the requested page and rebuilds it in one call.
    discovery.expireSearches(renamedCatalogue(65, "过期后"));
    await page.getByRole("button", { name: "第 3 页" }).click();
    await expect(currentPage).toHaveText("3");
    await expect(firstTitle).toHaveText("应用统计过期后 25");
    await capture(page, `47-search-expired-page-3-${visitor}`);
    await capture(page, `47-search-expired-page-3-${visitor}-narrow`, narrow);

    await page.setViewportSize(desktop);
    await page.getByRole("button", { name: "下一页" }).click();
    await expect(currentPage).toHaveText("4");
    await expect(firstTitle).toHaveText("应用统计过期后 37");
    await capture(page, `48-search-expired-page-4-${visitor}`);

    discovery.reindex([], { warm: true });
    await page.getByRole("button", { name: "上一页" }).click();
    await expect(page.getByText("搜索结果已更新，已返回第 1 页")).toBeVisible();
    await expect(page.getByText("没有找到符合条件的课程。")).toBeVisible();
    await capture(page, `49-search-reindexed-empty-${visitor}`);
    await capture(page, `49-search-reindexed-empty-${visitor}-narrow`, narrow);
  });
}
