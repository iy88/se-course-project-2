import { expect, test } from "@playwright/test";
import { createAccountDouble } from "./support/fake-account-api.mjs";
import {
  cataloguePages,
  createDiscoveryDouble,
  pagedKeyword,
} from "./support/fake-discovery-api.mjs";
import { collectCourseSearches } from "./support/course-search.mjs";
import { signOut } from "./support/session.mjs";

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

function expectPlainKeywordRequest(search, endpoint, page, indexVersion) {
  expect(search.pathname).toBe(endpoint);
  expect([...search.searchParams.keys()].sort()).toEqual(["keyword", "page", "size"]);
  expect(search.searchParams.get("keyword")).toBe(pagedKeyword);
  expect(search.searchParams.get("page")).toBe(String(page));
  expect(search.searchParams.get("size")).toBe(String(pageSize));
  expect(search.sentIndexVersion).toBe(indexVersion);
}

for (const signedIn of [true, false]) {
  const visitor = signedIn ? "signed-in" : "anonymous";

  test(`${visitor} keyword pages resend the original filters with page and size`, async ({
    page,
  }) => {
    const account = createAccountDouble();
    if (signedIn) account.signInAs("student@example.test");
    await account.attach(page);
    await createDiscoveryDouble({ catalogue: taggedCatalogue(65) }).attach(page);
    const searches = collectCourseSearches(page);
    const endpoint = signedIn ? "/api/v1/courses" : "/api/v1/public/courses";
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

  test(`${visitor} moves a stale page request to page 1 and then pages with the new version`, async ({
    page,
  }) => {
    const account = createAccountDouble();
    if (signedIn) account.signInAs("student@example.test");
    await account.attach(page);
    const discovery = createDiscoveryDouble({ catalogue: taggedCatalogue(65) });
    await discovery.attach(page);
    const searches = collectCourseSearches(page);
    const endpoint = signedIn ? "/api/v1/courses" : "/api/v1/public/courses";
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
    if (!signedIn) await page.setViewportSize({ width: 390, height: 844 });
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

  test(`${visitor} rebuilds an expired ranking on the requested page in one call`, async ({
    page,
  }) => {
    const account = createAccountDouble();
    if (signedIn) account.signInAs("student@example.test");
    await account.attach(page);
    const discovery = createDiscoveryDouble({ catalogue: taggedCatalogue(65) });
    await discovery.attach(page);
    const searches = collectCourseSearches(page);
    const endpoint = signedIn ? "/api/v1/courses" : "/api/v1/public/courses";
    const current = page.locator('.search-pagination [aria-current="page"]');
    const firstTitle = page.locator(".course-card-title").first();

    await page.goto(filteredKeywordUrl);
    await expect(page.locator(".course-card")).toHaveCount(12);
    await page.getByRole("button", { name: "下一页" }).click();
    await expect(current).toHaveText("2");
    await expect(firstTitle).toHaveText(`${pagedKeyword}专题 13`);
    await expect.poll(() => searches.length).toBe(2);

    // The cache expired without moving the version: the same page is rebuilt in one request.
    discovery.expireSearches(renamedCatalogue(65, "过期后"));
    await page.getByRole("button", { name: "下一页" }).click();
    await expect(current).toHaveText("3");
    await expect(firstTitle).toHaveText(`${pagedKeyword}过期后 25`);
    await expect(page.getByText(resetNotice)).toHaveCount(0);
    await expect.poll(() => searches.length).toBe(3);
    expectKeywordRequest(searches[2], endpoint, 3, "gtest:1");
    await page.waitForTimeout(250);
    expect(searches).toHaveLength(3);

    await page.getByRole("button", { name: "下一页" }).click();
    await expect(current).toHaveText("4");
    await expect(firstTitle).toHaveText(`${pagedKeyword}过期后 37`);
    await expect.poll(() => searches.length).toBe(4);
    expectKeywordRequest(searches[3], endpoint, 4, "gtest:1");
    await page.waitForTimeout(250);
    expect(searches).toHaveLength(4);
  });
}

test("an index change to zero results still explains the reset without another request", async ({
  page,
}) => {
  await createAccountDouble().attach(page);
  const discovery = createDiscoveryDouble({ catalogue: cataloguePages(30) });
  await discovery.attach(page);
  const searches = collectCourseSearches(page);
  await page.goto(keywordUrl);
  await expect(page.locator(".course-card")).toHaveCount(12);
  await expect(page.getByText(resetNotice)).toHaveCount(0);
  discovery.reindex([], { warm: true });
  await page.getByRole("button", { name: "第 3 页" }).click();
  await expect(page.getByText(resetNotice)).toBeVisible();
  await expect(page.getByText("没有找到符合条件的课程。")).toBeVisible();
  await expect(page.locator(".search-pagination")).toHaveCount(0);
  expect(searches).toHaveLength(2);
  expectPlainKeywordRequest(searches[1], "/api/v1/public/courses", 3, "gtest:1");
});

test("a retry keeps the requested page and the original filters", async ({ page }) => {
  const account = createAccountDouble();
  const discovery = createDiscoveryDouble({ catalogue: taggedCatalogue(65) });
  await account.attach(page);
  await discovery.attach(page);
  const searches = collectCourseSearches(page);
  const endpoint = "/api/v1/public/courses";

  await page.goto(filteredKeywordUrl);
  await expect(page.locator(".course-card")).toHaveCount(12);
  await page.getByRole("button", { name: "下一页" }).click();
  await expect.poll(() => searches.length).toBe(2);

  discovery.failSearch();
  await page.getByRole("button", { name: "下一页" }).click();
  await expect(page.getByRole("alert")).toContainText("暂时无法加载课程");
  await expect.poll(() => searches.length).toBe(3);
  expectKeywordRequest(searches[2], endpoint, 3, "gtest:1");
  await page.waitForTimeout(250);
  expect(searches).toHaveLength(3);

  discovery.clearFailures();
  await page.getByRole("alert").getByRole("button", { name: "重试" }).click();
  await expect(page.locator(".course-card")).toHaveCount(12);
  await expect.poll(() => searches.length).toBe(4);
  expectKeywordRequest(searches[3], endpoint, 3, "gtest:1");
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

test("an anonymous directory pages only with cursors it already received", async ({ page }) => {
  const account = createAccountDouble();
  await account.attach(page);
  await createDiscoveryDouble({ catalogue: cataloguePages(65) }).attach(page);
  const searches = collectCourseSearches(page);

  await page.goto("/courses");
  const cards = page.locator(".course-card");
  const nav = page.getByRole("navigation", { name: "课程分页" });
  const numbers = nav.locator("button:not(:has(svg))");
  await expect(cards).toHaveCount(12);
  await expect(page.locator(".search-summary")).toHaveText("本页 12 门课程（公开结果）");
  await expect(numbers).toHaveText(["1", "2"]);
  await expect.poll(() => searches.length).toBe(1);
  expect(searches[0].pathname).toBe("/api/v1/public/courses");
  expect([...searches[0].searchParams.keys()]).toEqual(["limit"]);
  expect(searches[0].searchParams.get("limit")).toBe("12");
  expect(searches[0].sentIndexVersion).toBeUndefined();

  await nav.getByRole("button", { name: "第 2 页" }).click();
  await expect(numbers).toHaveText(["1", "2", "3"]);
  await expect.poll(() => searches.length).toBe(2);
  expect([...searches[1].searchParams.keys()].sort()).toEqual(["cursor", "limit"]);
  expect(searches[1].searchParams.get("cursor")).toBe("12");

  await nav.getByRole("button", { name: "第 3 页" }).click();
  await expect(numbers).toHaveText(["1", "2", "3", "4"]);
  await expect.poll(() => searches.length).toBe(3);
  expect(searches[2].searchParams.get("cursor")).toBe("24");

  await nav.getByRole("button", { name: "第 4 页" }).click();
  await expect(numbers).toHaveText(["2", "3", "4", "5"]);
  await expect.poll(() => searches.length).toBe(4);
  expect(searches[3].searchParams.get("cursor")).toBe("36");
  // No forward cursor was guessed or prefetched beyond the one the current page returned.
  for (const search of searches) {
    expect(search.pathname).toBe("/api/v1/public/courses");
    expect(search.searchParams.get("limit")).toBe("12");
    // A cursor-only directory never carries the keyword paging header.
    expect(search.sentIndexVersion).toBeUndefined();
  }
});

test("a signed-in directory keeps page and size", async ({ page }) => {
  const account = createAccountDouble();
  account.signInAs("student@example.test");
  await account.attach(page);
  await createDiscoveryDouble({ catalogue: cataloguePages(65) }).attach(page);
  const searches = collectCourseSearches(page);

  await page.goto("/courses");
  await expect(page.locator(".course-card")).toHaveCount(12);
  await expect(page.locator(".search-summary")).toHaveText("共 65 门课程");
  await expect.poll(() => searches.length).toBe(1);
  expect(searches[0].pathname).toBe("/api/v1/courses");
  expect([...searches[0].searchParams.keys()].sort()).toEqual(["page", "size"]);
  expect(searches[0].searchParams.get("page")).toBe("1");
  expect(searches[0].searchParams.get("size")).toBe("12");
  expect(searches[0].sentIndexVersion).toBeUndefined();

  await page.getByRole("button", { name: "第 3 页" }).click();
  await expect(page.locator('.search-pagination [aria-current="page"]')).toHaveText("3");
  await expect.poll(() => searches.length).toBe(2);
  expect([...searches[1].searchParams.keys()].sort()).toEqual(["page", "size"]);
  expect(searches[1].searchParams.get("page")).toBe("3");
  expect(searches[1].searchParams.get("size")).toBe("12");
  expect(searches[1].sentIndexVersion).toBeUndefined();
});

test("a session change starts a fresh keyword search on the matching endpoint", async ({
  page,
}) => {
  const account = createAccountDouble();
  await account.attach(page);
  await createDiscoveryDouble({ catalogue: taggedCatalogue(65) }).attach(page);
  const searches = collectCourseSearches(page);

  await page.goto(keywordUrl);
  await expect(page.locator(".course-card")).toHaveCount(12);
  await page.getByRole("button", { name: "下一页" }).click();
  await expect.poll(() => searches.length).toBe(2);
  expectPlainKeywordRequest(searches[1], "/api/v1/public/courses", 2, "gtest:1");

  await page.goto("/login");
  await page.getByLabel("邮箱").fill("student@example.test");
  await page.getByLabel("密码").fill("mock-pass-1234");
  await page.getByRole("button", { name: "登录", exact: true }).click();
  await expect(page.getByRole("heading", { name: "学习空间", level: 1 })).toBeVisible();
  await page.goto(keywordUrl);
  await expect(page.locator(".course-card")).toHaveCount(12);
  await expect.poll(() => searches.length).toBe(3);
  expectPlainKeywordRequest(searches[2], "/api/v1/courses", 1, undefined);

  await signOut(page, "示例学生");
  await page.goto(keywordUrl);
  await expect(page.locator(".course-card")).toHaveCount(12);
  await expect.poll(() => searches.length).toBe(4);
  expectPlainKeywordRequest(searches[3], "/api/v1/public/courses", 1, undefined);
});
