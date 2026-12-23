import { expect, test } from "@playwright/test";
import { createAccountDouble } from "./support/fake-account-api.mjs";
import {
  cataloguePages,
  createDiscoveryDouble,
  pagedKeyword,
} from "./support/fake-discovery-api.mjs";
import { collectCourseSearches } from "./support/course-search.mjs";

const categoryId = "00000000-0000-4000-8000-000000001002";
const tagId = "00000000-0000-4000-8000-000000003004";
const keywordUrl = `/courses?keyword=${encodeURIComponent(pagedKeyword)}`;
const filteredKeywordUrl = `${keywordUrl}&category=${categoryId}&tagIds=${tagId}`;
const pageSize = 12;
const resetNotice = "搜索结果已更新，已返回第 1 页";

function taggedCatalogue(length) {
  return cataloguePages(length).map((item) => ({ ...item, tagIds: [tagId] }));
}

function renamedCatalogue(length, suffix) {
  return taggedCatalogue(length).map((item, index) => ({
    ...item,
    name: `${pagedKeyword}${suffix} ${index + 1}`,
  }));
}

function expectKeywordRequest(search, endpoint, page, indexVersion) {
  expect(search.pathname).toBe(endpoint);
  expect([...search.searchParams.keys()].sort()).toEqual([
    "categoryId",
    "keyword",
    "page",
    "size",
    "tagIds",
  ]);
  expect(search.searchParams.get("keyword")).toBe(pagedKeyword);
  expect(search.searchParams.get("categoryId")).toBe(categoryId);
  expect(search.searchParams.getAll("tagIds")).toEqual([tagId]);
  expect(search.searchParams.get("page")).toBe(String(page));
  expect(search.searchParams.get("size")).toBe(String(pageSize));
  expect(search.sentIndexVersion).toBe(indexVersion);
}

test("signed-in keyword pages resend the original filters with page and size", async ({ page }) => {
  const account = createAccountDouble();
  account.signInAs("student@example.test");
  await account.attach(page);
  await createDiscoveryDouble({ catalogue: taggedCatalogue(65) }).attach(page);
  const searches = collectCourseSearches(page);
  const endpoint = "/api/v1/courses";
  const current = page.locator('.search-pagination [aria-current="page"]');
  const firstTitle = page.locator(".course-card-title").first();

  await page.goto(filteredKeywordUrl);
  await expect(page.locator(".course-card")).toHaveCount(12);
  await expect(page.locator(".search-summary")).toContainText("可翻 65 门课程");
  await expect.poll(() => searches.length).toBe(1);
  expectKeywordRequest(searches[0], endpoint, 1, undefined);
  // The first response is not followed by a probe for the next page.
  await page.waitForTimeout(250);
  expect(searches).toHaveLength(1);

  await page.getByRole("button", { name: "第 3 页" }).click();
  await expect(current).toHaveText("3");
  await expect.poll(() => searches.length).toBe(2);
  expectKeywordRequest(searches[1], endpoint, 3, "gtest:1");
  await page.waitForTimeout(250);
  expect(searches).toHaveLength(2);

  // Returning to an earlier page sends the original filters again instead of reusing it.
  await page.getByRole("button", { name: "第 1 页" }).click();
  await expect(current).toHaveText("1");
  await expect(firstTitle).toHaveText(`${pagedKeyword}专题 1`);
  await expect.poll(() => searches.length).toBe(3);
  expectKeywordRequest(searches[2], endpoint, 1, "gtest:1");

  await page.getByRole("button", { name: "第 3 页" }).click();
  await expect(current).toHaveText("3");
  await expect(firstTitle).toHaveText(`${pagedKeyword}专题 25`);
  await expect.poll(() => searches.length).toBe(4);
  expectKeywordRequest(searches[3], endpoint, 3, "gtest:1");
  await page.waitForTimeout(250);
  expect(searches).toHaveLength(4);
});

test("signed-in moves a stale page request to page 1 and then pages with the new version", async ({
  page,
}) => {
  const account = createAccountDouble();
  account.signInAs("student@example.test");
  await account.attach(page);
  const discovery = createDiscoveryDouble({ catalogue: taggedCatalogue(65) });
  await discovery.attach(page);
  const searches = collectCourseSearches(page);
  const endpoint = "/api/v1/courses";
  const current = page.locator('.search-pagination [aria-current="page"]');
  const numbers = page.locator(".search-pagination button:not(:has(svg))");
  const firstTitle = page.locator(".course-card-title").first();

  await page.goto(filteredKeywordUrl);
  await expect(page.locator(".course-card")).toHaveCount(12);
  await page.getByRole("button", { name: "下一页" }).click();
  await expect(current).toHaveText("2");
  await expect(firstTitle).toHaveText(`${pagedKeyword}专题 13`);
  await expect.poll(() => searches.length).toBe(2);
  expectKeywordRequest(searches[0], endpoint, 1, undefined);
  expectKeywordRequest(searches[1], endpoint, 2, "gtest:1");

  await expect(page.getByText(resetNotice)).toHaveCount(0);
  // Another user already published the same-generation revision, so the new ranking is warm.
  discovery.reindex(renamedCatalogue(30, "新版"), { warm: true });
  // Requesting page 2 with the old version comes back as the first page of the new ranking.
  // The page follows that response without a second request.
  await page.getByRole("button", { name: "第 2 页" }).click();
  await expect(current).toHaveText("1");
  await expect(page.locator(".search-summary")).toContainText("可翻 30 门课程");
  await expect(firstTitle).toHaveText(`${pagedKeyword}新版 1`);
  await expect(numbers).toHaveText(["1", "2", "3"]);
  await expect(page.getByText(resetNotice)).toBeInViewport();
  await expect.poll(() => searches.length).toBe(3);
  expectKeywordRequest(searches[2], endpoint, 2, "gtest:1");
  await page.waitForTimeout(250);
  expect(searches).toHaveLength(3);

  // The next page starts from the version returned with page 1, not the stale one.
  await page.getByRole("button", { name: "下一页" }).click();
  await expect(current).toHaveText("2");
  await expect(firstTitle).toHaveText(`${pagedKeyword}新版 13`);
  await expect(page.getByText(resetNotice)).toHaveCount(0);
  await expect.poll(() => searches.length).toBe(4);
  expectKeywordRequest(searches[3], endpoint, 2, "gtest:2");
  await page.waitForTimeout(250);
  expect(searches).toHaveLength(4);

  // Back navigation is revalidated again with the current version.
  await page.getByRole("button", { name: "上一页" }).click();
  await expect(current).toHaveText("1");
  await expect(firstTitle).toHaveText(`${pagedKeyword}新版 1`);
  await expect.poll(() => searches.length).toBe(5);
  expectKeywordRequest(searches[4], endpoint, 1, "gtest:2");
});

test("a superseded page response cannot replace the next search", async ({ page }) => {
  const account = createAccountDouble();
  const discovery = createDiscoveryDouble({ catalogue: cataloguePages(65) });
  await account.attach(page);
  await discovery.attach(page);
  const searches = collectCourseSearches(page);
  const cards = page.locator(".course-card");
  const firstTitle = page.locator(".course-card-title").first();

  await page.goto(keywordUrl);
  await expect(cards).toHaveCount(12);
  discovery.delayNextSearch(400);
  await page.getByRole("button", { name: "下一页" }).click();
  await expect.poll(() => searches.length).toBe(2);

  await page.locator("#course-search-input").fill(`${pagedKeyword}专题 60`);
  await page.locator(".course-search-form").getByRole("button", { name: "搜索" }).click();
  await expect(cards).toHaveCount(1);
  await expect(firstTitle).toHaveText(`${pagedKeyword}专题 60`);
  await expect.poll(() => searches.length).toBe(3);

  // The delayed second page cannot overwrite the results of the new search when it settles.
  await page.waitForTimeout(600);
  await expect(cards).toHaveCount(1);
  await expect(firstTitle).toHaveText(`${pagedKeyword}专题 60`);
  expect(searches).toHaveLength(3);
});

for (const [name, signedIn, url, width] of [
  ["登录课程目录", true, "/courses", 1280],
  ["公开课程目录", false, "/courses", 390],
  ["关键词搜索", true, keywordUrl, 1280],
]) {
  test(`${name}刷新后首次翻页和返回时保持滚动位置`, async ({ page }) => {
    await page.setViewportSize({ width, height: 720 });
    const account = createAccountDouble();
    if (signedIn) account.signInAs("student@example.test");
    await account.attach(page);
    await createDiscoveryDouble({ catalogue: cataloguePages(36) }).attach(page);
    const firstTitle = page.locator(".course-card-title").first();
    const pager = page.getByRole("navigation", { name: "课程分页" });
    await page.goto(url);
    await expect(pager).toBeVisible();
    await page.reload();
    await expect(firstTitle).toHaveText(`${pagedKeyword}专题 1`);
    await page.evaluate(() => window.scrollTo(0, document.documentElement.scrollHeight));
    const position = () => page.evaluate(() => window.scrollY);
    const before = await position();
    expect(before).toBeGreaterThan(100);

    const endpoint = signedIn ? "**/api/v1/courses?**" : "**/api/v1/public/courses?**";
    const gate = Promise.withResolvers();
    await page.route(
      endpoint,
      async (route) => {
        await gate.promise;
        await route.fallback();
      },
      { times: 1 },
    );
    const request = page.waitForRequest(endpoint);
    await pager.getByRole("button", { name: "第 2 页" }).click();
    await request;
    try {
      expect(await position()).toBe(before);
      await expect(pager).toBeInViewport();
      await expect(page.locator(".course-grid")).toHaveAttribute("aria-busy", "true");
    } finally {
      gate.resolve();
    }
    await expect(firstTitle).toHaveText(`${pagedKeyword}专题 13`);
    await expect(pager.locator('[aria-current="page"]')).toHaveText("2");
    expect(await position()).toBe(before);
    await pager.getByRole("button", { name: "上一页" }).click();
    await expect(firstTitle).toHaveText(`${pagedKeyword}专题 1`);
    expect(await position()).toBe(before);
  });
}
