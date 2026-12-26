import { attachCourseWithoutSectionHistory } from "./support/fake-recent-learning.mjs";
import { expect, test } from "@playwright/test";
import { createAccountDouble } from "./support/fake-account-api.mjs";
import { createDiscoveryDouble } from "./support/fake-discovery-api.mjs";
import { READING_IDS, createReadingDouble } from "./support/fake-reading-api.mjs";

const courseId = "00000000-0000-4000-8000-000000002001";
const detailRequest = /^\/api\/v1\/courses\/[0-9a-f-]{36}(?:\/|$)/iu;

function collectDetailRequests(page) {
  const requests = [];
  page.on("request", (request) => {
    const pathname = new URL(request.url()).pathname;
    if (detailRequest.test(pathname)) requests.push(pathname);
  });
  return requests;
}

async function attachDoubles(page) {
  const account = createAccountDouble();
  const discovery = createDiscoveryDouble();
  await account.attach(page);
  await discovery.attach(page);
  return { account, discovery };
}

async function expectLogin(page, target) {
  await expect(page).toHaveURL(`/login?redirect=${encodeURIComponent(target)}`);
  await expect(page.getByRole("heading", { name: "登录", level: 1 })).toBeVisible();
}

test("an anonymous discovery card click goes straight to login", async ({ page }) => {
  await attachDoubles(page);
  const details = collectDetailRequests(page);

  await page.goto("/");
  const group = page.locator(".discovery-group").filter({ hasText: "计算机科学" });
  await group.locator(".course-card-link").first().click();

  await expectLogin(page, `/courses/${courseId}`);
  expect(details).toHaveLength(0);
});

const coursePath = `/courses/${READING_IDS.courseId}`;
const sectionPath = `${coursePath}/sections/${READING_IDS.sections.concept}`;

for (const [target, title] of [
  [coursePath, "数据结构示例课"],
  [sectionPath, "1.2 第一个概念"],
]) {
  test(`anonymous access returns to ${title} after sign-in`, async ({ page }) => {
    await attachDoubles(page);
    const reading = createReadingDouble();
    await reading.attach(page);
    await attachCourseWithoutSectionHistory(page);
    const details = collectDetailRequests(page);

    await page.goto(target);
    await expectLogin(page, target);
    expect(details).toHaveLength(0);

    await page.getByLabel("邮箱").fill("student@example.test");
    await page.getByLabel("密码").fill("mock-pass-1234");
    await page.getByRole("button", { name: "登录", exact: true }).click();

    await expect(page).toHaveURL(target);
    await expect(page.getByRole("heading", { name: title, level: 1 })).toBeVisible();
    await expect(page.getByRole("navigation", { name: "课程目录" })).toBeVisible();
    if (target === coursePath) {
      await expect(page.getByRole("link", { name: "开始学习" })).toBeVisible();
    }
    await expect.poll(() => details.length).toBeGreaterThan(0);
    await expect.poll(() => reading.visitCalls.length).toBe(1);
  });

  test(`an expired session on ${title} keeps the reading target`, async ({ page }) => {
    const { account } = await attachDoubles(page);
    account.signInAs("student@example.test");
    await createReadingDouble().attach(page);
    await page.route(
      (url) => url.pathname === `/api/v1${target}`,
      (route) =>
        route.fulfill({
          status: 401,
          json: { code: "AUTHENTICATION_REQUIRED", message: "需要登录。" },
        }),
    );

    await page.goto(target);
    await expectLogin(page, target);
  });
}

test("an invalid course address stays on the not-found page", async ({ page }) => {
  await attachDoubles(page);
  await page.goto("/courses/not-a-course");
  await expect(page.getByRole("heading", { name: "页面未找到" })).toBeVisible();
});
