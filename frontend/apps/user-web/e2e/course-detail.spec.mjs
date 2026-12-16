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

test("anonymous discovery card opens the course detail guard as 403", async ({ page }) => {
  await attachDoubles(page);
  const details = collectDetailRequests(page);

  await page.goto("/");
  const group = page.locator(".discovery-group").filter({ hasText: "计算机科学" });
  await group.locator(".course-card-link").first().click();

  await expect(page).toHaveURL(new RegExp(`/courses/${courseId}$`));
  await expect(page.getByText("403", { exact: true })).toBeVisible();
  await expect(page.getByRole("heading", { name: "登录后可查看课程详情" })).toBeVisible();
  await expect(
    page.locator(".forbidden-card").getByRole("link", { name: "登录", exact: true }),
  ).toHaveAttribute("href", `/login?redirect=${encodeURIComponent(`/courses/${courseId}`)}`);
  await expect(
    page.locator(".forbidden-card").getByRole("link", { name: "返回课程列表" }),
  ).toHaveAttribute("href", "/courses");
  expect(details).toHaveLength(0);
});

test("anonymous search card and direct course URL both render 403 without a detail request", async ({
  page,
}) => {
  await attachDoubles(page);
  const details = collectDetailRequests(page);

  await page.goto("/courses");
  await page.locator("#course-search-input").fill("图");
  await page.locator(".course-search-form").getByRole("button", { name: "搜索" }).click();
  await page.locator(".course-card-link").first().click();
  await expect(page).toHaveURL(new RegExp(`/courses/${courseId}$`));
  await expect(page.getByRole("heading", { name: "登录后可查看课程详情" })).toBeVisible();

  await page.goto(`/courses/${courseId}`);
  await expect(page.getByText("403", { exact: true })).toBeVisible();
  await expect(page.getByRole("heading", { name: "登录后可查看课程详情" })).toBeVisible();
  expect(details).toHaveLength(0);
});

test("an invalid course UUID keeps the 404 page even if the session cannot be checked", async ({
  page,
}) => {
  const { account } = await attachDoubles(page);
  account.fail({ session: { status: 503, code: "SESSION_UNAVAILABLE", message: "稍后重试。" } });
  const details = collectDetailRequests(page);

  for (const path of ["/courses/not-a-uuid", `/courses/${courseId}%2Fsections%2F${courseId}`]) {
    await page.goto(path);
    await expect(page.getByText("404", { exact: true })).toBeVisible();
    await expect(page.getByRole("heading", { name: "页面未找到" })).toBeVisible();
    await expect(page.getByText("403", { exact: true })).toHaveCount(0);
  }
  expect(details).toHaveLength(0);
});

test("a signed-in student opens the course home directly and confirms the course visit once", async ({
  page,
}) => {
  const { account } = await attachDoubles(page);
  account.signInAs("student@example.test");
  const reading = createReadingDouble();
  await reading.attach(page);

  await page.goto(`/courses/${READING_IDS.courseId}`);

  await expect(page.getByRole("heading", { name: "数据结构示例课", level: 1 })).toBeVisible();
  await expect(page.getByRole("navigation", { name: "课程目录" })).toBeVisible();
  await expect(page.getByRole("link", { name: "开始学习" })).toBeVisible();
  await expect(page.getByText("404", { exact: true })).toHaveCount(0);
  await expect(page.getByText("403", { exact: true })).toHaveCount(0);
  await expect.poll(() => reading.visitCalls.length).toBe(1);
  expect(reading.visitCalls[0].courseId).toBe(READING_IDS.courseId);
  expect(reading.visitCalls[0].sectionId).toBeUndefined();
});

test("a failed session check shows the existing retry view instead of a 403", async ({ page }) => {
  const { account } = await attachDoubles(page);
  account.fail({ session: { status: 503, code: "SESSION_UNAVAILABLE", message: "稍后重试。" } });
  const details = collectDetailRequests(page);

  await page.goto(`/courses/${courseId}`);

  await expect(page.getByRole("heading", { name: "无法确认登录状态" })).toBeVisible();
  await expect(page.getByRole("button", { name: "重试" })).toBeVisible();
  await expect(page.getByText("403", { exact: true })).toHaveCount(0);
  expect(details).toHaveLength(0);
});

test("anonymous course login preserves the requested course and returns to it after sign-in", async ({
  page,
}) => {
  await attachDoubles(page);
  const reading = createReadingDouble();
  await reading.attach(page);
  const details = collectDetailRequests(page);
  const coursePath = `/courses/${READING_IDS.courseId}`;

  await page.goto(coursePath);
  const loginLink = page
    .locator(".forbidden-card")
    .getByRole("link", { name: "登录", exact: true });
  await expect(loginLink).toHaveAttribute(
    "href",
    `/login?redirect=${encodeURIComponent(coursePath)}`,
  );
  expect(details).toHaveLength(0);

  await loginLink.click();
  await expect(page).toHaveURL(/\/login\?redirect=/u);
  await page.getByLabel("邮箱").fill("student@example.test");
  await page.getByLabel("密码").fill("mock-pass-1234");
  await page.getByRole("button", { name: "登录", exact: true }).click();

  await expect(page).toHaveURL(new RegExp(`${coursePath}$`, "u"));
  await expect(page.getByRole("heading", { name: "数据结构示例课", level: 1 })).toBeVisible();
  await expect(page.getByRole("navigation", { name: "课程目录" })).toBeVisible();
  await expect(page.getByRole("link", { name: "开始学习" })).toBeVisible();
  await expect.poll(() => details.length).toBeGreaterThan(0);
  await expect.poll(() => reading.visitCalls.length).toBe(1);
});

test("403 and 404 state containers stay centered and usable at 360px", async ({ page }) => {
  await attachDoubles(page);
  await page.setViewportSize({ width: 360, height: 800 });

  await page.goto(`/courses/${courseId}`);
  const forbidden = await page.locator(".not-found-page").evaluate((card) => {
    const main = card.closest("main");
    if (!main) throw new Error("missing main");
    const cardBox = card.getBoundingClientRect();
    const mainBox = main.getBoundingClientRect();
    const actions = card.querySelector(".actions");
    return {
      display: getComputedStyle(main).display,
      leftMargin: cardBox.left - mainBox.left,
      centerOffset: (cardBox.left + cardBox.right) / 2 - (mainBox.left + mainBox.right) / 2,
      actionGap: actions ? getComputedStyle(actions).gap : "",
    };
  });
  expect(forbidden.display).toBe("grid");
  expect(forbidden.leftMargin).toBeGreaterThanOrEqual(15);
  expect(Math.abs(forbidden.centerOffset)).toBeLessThan(2);
  expect(forbidden.actionGap).toBe("12px");

  await page.goto("/courses/not-a-uuid");
  const notFound = await page.locator(".not-found-page").evaluate((pageRoot) => {
    const main = pageRoot.closest("main");
    if (!main) throw new Error("missing main");
    const pageBox = pageRoot.getBoundingClientRect();
    const mainBox = main.getBoundingClientRect();
    return {
      display: getComputedStyle(main).display,
      leftMargin: pageBox.left - mainBox.left,
      centerOffset: (pageBox.left + pageBox.right) / 2 - (mainBox.left + mainBox.right) / 2,
    };
  });
  expect(notFound.display).toBe("grid");
  expect(notFound.leftMargin).toBeGreaterThanOrEqual(15);
  expect(Math.abs(notFound.centerOffset)).toBeLessThan(2);

  await page.goto("/definitely-not-a-route");
  const wildcard = await page.locator(".not-found-page").evaluate((pageRoot) => {
    const main = pageRoot.closest("main");
    if (!main) throw new Error("missing main");
    const pageBox = pageRoot.getBoundingClientRect();
    const mainBox = main.getBoundingClientRect();
    return {
      display: getComputedStyle(main).display,
      centerOffset: (pageBox.left + pageBox.right) / 2 - (mainBox.left + mainBox.right) / 2,
    };
  });
  expect(wildcard.display).toBe("grid");
  expect(Math.abs(wildcard.centerOffset)).toBeLessThan(2);
});

test("the existing /forbidden variant uses the same centered shell", async ({ page }) => {
  const { account } = await attachDoubles(page);
  account.signInAs("pending@example.test");
  await page.setViewportSize({ width: 390, height: 800 });

  await page.goto("/forbidden");

  await expect(page.getByRole("heading", { name: "当前账号无法访问此页面" })).toBeVisible();
  const layout = await page.locator(".forbidden-card").evaluate((card) => {
    const main = card.closest("main");
    if (!main) throw new Error("missing main");
    const cardBox = card.getBoundingClientRect();
    const mainBox = main.getBoundingClientRect();
    return {
      display: getComputedStyle(main).display,
      leftMargin: cardBox.left - mainBox.left,
      centerOffset: (cardBox.left + cardBox.right) / 2 - (mainBox.left + mainBox.right) / 2,
    };
  });
  expect(layout.display).toBe("grid");
  expect(layout.leftMargin).toBeGreaterThanOrEqual(15);
  expect(Math.abs(layout.centerOffset)).toBeLessThan(2);
});
