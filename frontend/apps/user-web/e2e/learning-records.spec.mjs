import { expect, test } from "@playwright/test";
import { createAccountDouble } from "./support/fake-account-api.mjs";
import {
  createRecentLearningDouble,
  recentBrowsingPagesFixture,
  recentCoursesFixture,
} from "./support/fake-recent-learning.mjs";
import { createReadingDouble, READING_IDS } from "./support/fake-reading-api.mjs";

async function start(page, options) {
  const account = createAccountDouble();
  account.signInAs("student@example.test");
  const learning = createRecentLearningDouble(options);
  await account.attach(page);
  await learning.attach(page);
  return { account, learning };
}

function courseFixture(courseId, title, visitedAt, sectionId = READING_IDS.sections.concept) {
  return {
    courseId,
    title,
    cover: `/api/v1/public/course-covers/${courseId}`,
    visitedAt,
    resumeSection: {
      sectionId,
      title: "1.2 第一个概念",
      visitedAt,
    },
    visitedSectionIds: [READING_IDS.sections.start, sectionId],
  };
}

test("dashboard resumes up to four courses with real viewed-section progress", async ({ page }) => {
  const courses = recentCoursesFixture();
  courses.items.push(
    courseFixture("aaaaaaaa-aaaa-4aaa-8aaa-000000000010", "第二门课程", "2026-12-14T10:00:00Z"),
    courseFixture("aaaaaaaa-aaaa-4aaa-8aaa-000000000011", "第三门课程", "2026-12-13T10:00:00Z"),
    courseFixture("aaaaaaaa-aaaa-4aaa-8aaa-000000000012", "第四门课程", "2026-12-12T10:00:00Z"),
    courseFixture("aaaaaaaa-aaaa-4aaa-8aaa-000000000013", "第五门课程", "2026-12-11T10:00:00Z"),
  );
  const { learning } = await start(page, { courses });
  const reading = createReadingDouble();
  await reading.attach(page);
  await page.goto("/dashboard");

  const resume = page.getByRole("region", { name: "继续学习" });
  const cards = resume.getByRole("listitem");
  await expect(cards).toHaveCount(4);
  await expect(cards.nth(0)).toContainText("数据结构示例课");
  await expect(cards.nth(0).getByRole("link")).toHaveAttribute(
    "href",
    `/courses/${READING_IDS.courseId}/sections/${READING_IDS.sections.concept}`,
  );
  await expect(cards.nth(0)).toContainText("已浏览 2 / 4 节");
  await expect(cards.nth(0).getByRole("progressbar", { name: "章节进度" })).toHaveAttribute(
    "aria-valuenow",
    "2",
  );
  await expect(resume).not.toContainText("第五门课程");
  await expect(resume).not.toContainText("完成");
  expect(learning.state.requests.some((url) => url.endsWith("/me/recent-courses"))).toBe(true);
  expect(learning.state.requests.some((url) => url.includes("/me/recent-browsing?limit=3"))).toBe(
    true,
  );
  expect(learning.state.requests.some((url) => url.includes("learning-records"))).toBe(false);
});

test("dashboard preview nests latest section and material and links to all records", async ({
  page,
}) => {
  await start(page);
  const reading = createReadingDouble();
  await reading.attach(page);
  const opened = [];
  await page.context().route("**/api/v1/materials/*/open?**", (route) => {
    opened.push(new URL(route.request().url()));
    return route.fulfill({ contentType: "text/html", body: "Authorized material" });
  });
  await page.goto("/dashboard");

  const recent = page.getByRole("region", { name: "最近浏览" });
  await expect(recent.getByRole("listitem")).toHaveCount(3);
  await expect(recent.getByRole("listitem").first()).toContainText("1.2 第一个概念");
  await expect(recent.getByRole("listitem").first()).toContainText("概念速查.pdf");
  for (const name of ["1.2 第一个概念", "概念速查.pdf"]) {
    const row = recent
      .locator(".browse-preview-sub")
      .filter({ has: page.getByRole("link", { name }) });
    await expect(row.locator("svg")).toBeVisible();
  }
  await expect(recent.getByRole("link", { name: "显示全部记录" })).toHaveAttribute(
    "href",
    "/recent-browsing",
  );
  await expect(recent.getByRole("button")).toHaveCount(0);
  expect(opened).toHaveLength(0);

  const popupPromise = page.waitForEvent("popup");
  await recent.getByRole("link", { name: "概念速查.pdf" }).click();
  const popup = await popupPromise;
  await expect.poll(() => opened.length).toBe(1);
  expect(opened[0].searchParams.get("source")).toBe("COURSE_PAGE");
  expect(opened[0].searchParams.get("courseId")).toBe(READING_IDS.courseId);
  expect(opened[0].searchParams.get("visitId")).toMatch(/^[0-9a-f-]{36}$/u);
  await popup.close();

  await recent.getByRole("link", { name: "显示全部记录" }).click();
  await expect(page).toHaveURL(/\/recent-browsing$/);
  await expect(page.getByRole("heading", { name: "最近浏览", level: 1 })).toBeVisible();
});

test("recent browsing page shows period nodes, sticky rail and responsive cards", async ({
  page,
}) => {
  await start(page);
  const reading = createReadingDouble();
  await reading.attach(page);
  const opened = [];
  await page.context().route("**/api/v1/materials/*/open?**", (route) => {
    opened.push(new URL(route.request().url()));
    return route.fulfill({ contentType: "text/html", body: "Authorized material" });
  });
  await page.goto("/recent-browsing");

  await expect(page.getByRole("heading", { name: "今天", level: 2 })).toBeVisible();
  await expect(page.getByRole("heading", { name: "昨天", level: 2 })).toBeVisible();
  await expect(page.getByRole("heading", { name: "近一周", level: 2 })).toBeVisible();
  const today = page.locator(".browse-period").first();
  await expect(today.getByRole("link", { name: "数据结构示例课" }).first()).toHaveAttribute(
    "href",
    `/courses/${READING_IDS.courseId}`,
  );
  await expect(today.getByRole("link", { name: "1.2 第一个概念" })).toHaveAttribute(
    "href",
    `/courses/${READING_IDS.courseId}/sections/${READING_IDS.sections.concept}`,
  );
  await expect(today.getByRole("link", { name: "概念速查.pdf" })).toBeVisible();
  await expect(today.getByRole("link", { name: "步行路线讲义.pdf" })).toBeVisible();
  expect(
    await today.locator(".browse-period-rail").evaluate((el) => getComputedStyle(el).position),
  ).toBe("sticky");
  await expect(page.getByRole("heading", { name: "12月12日", level: 3 })).toBeVisible();

  const popupPromise = page.waitForEvent("popup");
  await today.getByRole("link", { name: "概念速查.pdf" }).click();
  const popup = await popupPromise;
  await expect.poll(() => opened.length).toBe(1);
  expect(opened[0].searchParams.get("source")).toBe("COURSE_PAGE");
  expect(opened[0].searchParams.get("courseId")).toBe(READING_IDS.courseId);
  await popup.close();

  await page.setViewportSize({ width: 390, height: 844 });
  const overflow = await page.evaluate(
    () => document.documentElement.scrollWidth > window.innerWidth + 1,
  );
  expect(overflow).toBe(false);
});

test("account menu opens recent browsing through the protected route", async ({ page }) => {
  await start(page);
  await page.goto("/dashboard");
  await page.getByRole("button", { name: /账号菜单：/u }).click();
  await page.getByRole("link", { name: "最近浏览" }).click();
  await expect(page).toHaveURL(/\/recent-browsing$/);
  await expect(page.getByRole("heading", { name: "最近浏览", level: 1 })).toBeVisible();
});

test("recent browsing aligns its title and icon return link at opposite ends", async ({ page }) => {
  await start(page);
  await page.goto("/recent-browsing");
  const title = page.getByRole("heading", { name: "最近浏览", level: 1 });
  const back = page.getByRole("link", { name: "返回学习空间" });
  await expect(back.locator("svg")).toBeVisible();
  for (const width of [1280, 390]) {
    await page.setViewportSize({ width, height: 844 });
    const headerBox = await page.locator(".browse-page-head").boundingBox();
    const titleBox = await title.boundingBox();
    const backBox = await back.boundingBox();
    expect(titleBox.x).toBeCloseTo(headerBox.x);
    expect(backBox.x + backBox.width).toBeCloseTo(headerBox.x + headerBox.width);
    expect(
      Math.abs(titleBox.y + titleBox.height / 2 - backBox.y - backBox.height / 2),
    ).toBeLessThan(1);
  }
  await back.click();
  await expect(page).toHaveURL(/\/dashboard$/);
});

test("infinite list offers a keyboard load entry, preserves loaded items on failure and retries", async ({
  page,
}) => {
  await page.addInitScript(() => {
    Object.defineProperty(window, "IntersectionObserver", { value: undefined, configurable: true });
  });
  const { learning } = await start(page, { browsing: recentBrowsingPagesFixture() });
  await page.goto("/recent-browsing");

  const firstItem = page.getByRole("link", { name: "数据结构示例课" }).first();
  await expect(firstItem).toBeVisible();
  await expect(page.getByRole("link", { name: "步行路线讲义.pdf" })).toHaveCount(0);
  const loadMore = page.getByRole("button", { name: "加载更多记录" });
  await expect(loadMore).toBeVisible();

  learning.state.browsingFailure = 503;
  await loadMore.click();
  const error = page.getByRole("alert");
  await expect(error).toContainText("加载更多记录失败");
  await expect(firstItem).toBeVisible();
  learning.state.browsingFailure = null;
  await error.getByRole("button", { name: "重试加载更多" }).click();
  await expect(page.getByRole("link", { name: "步行路线讲义.pdf" })).toBeVisible();
  await expect(page.getByRole("link", { name: "上周资料.pdf" })).toBeVisible();
  await expect(page.getByRole("link", { name: "数据结构示例课" })).toHaveCount(1);
});

test("recent browsing shows empty and unavailable states with retry", async ({ page }) => {
  const { learning } = await start(page, {
    browsing: { asOf: "2026-12-15T13:00:00Z", items: [], nextCursor: null },
  });
  learning.state.browsingFailure = 503;
  await page.goto("/recent-browsing");
  await expect(page.getByRole("alert")).toContainText("最近浏览暂不可用");
  learning.state.browsingFailure = null;
  await page.getByRole("button", { name: "重试最近浏览" }).click();
  await expect(page.getByText("暂无最近浏览记录。")).toBeVisible();
});

test("recent browsing loads the next page automatically near the end", async ({ page }) => {
  const { learning } = await start(page, { browsing: recentBrowsingPagesFixture() });
  await page.goto("/recent-browsing");
  await expect(page.getByRole("link", { name: "步行路线讲义.pdf" })).toBeVisible();
  await expect(page.getByRole("link", { name: "上周资料.pdf" })).toBeVisible();
  const browsingRequests = learning.state.requests.filter((url) => url.includes("recent-browsing"));
  expect(browsingRequests.length).toBeGreaterThanOrEqual(2);
  await expect(page.getByRole("link", { name: "数据结构示例课" })).toHaveCount(1);
  await expect(page.getByRole("link", { name: "上周资料.pdf" })).toHaveCount(1);
});
