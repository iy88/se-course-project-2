import { mkdirSync, rmSync } from "node:fs";
import { resolve } from "node:path";
import { expect, test } from "@playwright/test";
import { createAccountDouble } from "./support/fake-account-api.mjs";
import { accountMenuTrigger, openAccountMenu } from "./support/session.mjs";
import { createLearningRecordsDouble } from "./support/fake-learning-records.mjs";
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

async function signIn(page, email) {
  await page.goto("/login");
  await page.getByLabel("邮箱").fill(email);
  await page.getByLabel("密码").fill("mock-pass-1234");
  await page.getByRole("button", { name: "登录", exact: true }).click();
}

test.beforeAll(() => {
  rmSync(outputDirectory, { recursive: true, force: true });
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
  const learning = createLearningRecordsDouble();
  await account.attach(page);
  await learning.attach(page);
  const release = learning.holdNext();
  await page.goto("/dashboard");
  const panel = page.getByRole("region", { name: "我的学习" });
  await expect(panel.getByRole("status")).toHaveText("正在读取学习记录…");
  await capture(page, "34-learning-records-loading");
  release();
  await expect(panel.getByRole("region", { name: "最近浏览" })).toBeVisible();
  await capture(page, "31-learning-records-desktop");
  await capture(page, "32-learning-records-mobile", narrow);
  learning.state.failure = 503;
  await panel.getByRole("button", { name: "刷新记录" }).click();
  await expect(panel.getByRole("alert")).toContainText("学习记录暂不可用");
  await capture(page, "33-learning-records-unavailable", desktop);
  learning.state.failure = null;
  learning.state.records = { courses: [], uncategorizedMaterials: [], uncategorizedQuestions: [] };
  await panel.getByRole("button", { name: "刷新记录" }).click();
  await expect(panel.getByText("暂无学习记录。")).toBeVisible();
  await capture(page, "35-learning-records-empty");
  learning.state.failure = 403;
  await panel.getByRole("button", { name: "刷新记录" }).click();
  await expect(panel.getByRole("alert")).toContainText("当前账号无权查看学习记录");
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

  await page.goto(`${coursePath}/sections/${READING_IDS.sections.concept}`);
  await expect(page.getByRole("heading", { name: "1.2 第一个概念", level: 1 })).toBeVisible();
  await expect(page.getByText("（第 1 版）")).toBeVisible();
  await capture(page, "26-section-reading");

  await page.getByRole("button", { name: "反馈本节内容" }).click();
  await expect(page.getByRole("region", { name: "反馈本节内容" })).toBeVisible();
  await capture(page, "27-section-feedback");
  await page.getByRole("button", { name: "取消" }).click();

  await page.setViewportSize(narrow);
  await page.getByRole("button", { name: "展开课程目录" }).click();
  await expect(
    page.getByRole("navigation", { name: "课程目录" }).getByRole("link", { name: "2.1 跨章进阶" }),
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
  await expect(article.locator("img, iframe, a.reading-reference-open")).toHaveCount(0);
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
  await expect(article.getByRole("link", { name: "打开资料（图片）" })).toHaveAttribute(
    "href",
    new RegExp(`/references/${imageReferenceId}/open\\?contentId=`, "u"),
  );
  await expect(article.getByRole("link", { name: "打开资料（下载）" })).toHaveAttribute(
    "href",
    /\/references\/eeeeeeee-eeee-4eee-8eee-000000000003\/open\?contentId=/u,
  );
  await expect.poll(() => imageOpens().length).toBe(2);
  expect(reading.materialOpenRequests.length).toBe(opensBeforeValidation + 1);
  await capture(page, "30-section-revalidation-validated");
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
