import { expect, test } from "@playwright/test";
import { createAccountDouble } from "./support/fake-account-api.mjs";
import {
  cataloguePages,
  createDiscoveryDouble,
  pagedKeyword,
} from "./support/fake-discovery-api.mjs";
import { collectCourseSearches } from "./support/course-search.mjs";
import { signOut } from "./support/session.mjs";

const uuidPattern = /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/iu;
const keywordUrl = `/courses?keyword=${encodeURIComponent(pagedKeyword)}`;

for (const signedIn of [true, false]) {
  test(`${signedIn ? "signed-in" : "anonymous"} keyword search builds once and pages with its snapshot id`, async ({
    page,
  }) => {
    const account = createAccountDouble();
    if (signedIn) account.signInAs("student@example.test");
    await account.attach(page);
    const discovery = createDiscoveryDouble({ catalogue: cataloguePages(65) });
    await discovery.attach(page);
    const searches = collectCourseSearches(page);
    const endpoint = signedIn ? "/api/v1/courses" : "/api/v1/public/courses";

    await page.goto(keywordUrl);
    const cards = page.locator(".course-card");
    await expect(cards).toHaveCount(12);
    await expect(page.locator(".search-summary")).toContainText("可翻 65 门课程");
    await expect.poll(() => searches.length).toBe(1);
    const first = searches[0].searchParams;
    expect(searches[0].pathname).toBe(endpoint);
    expect(first.get("page")).toBe("1");
    expect(first.get("size")).toBe("12");
    expect(first.get("searchId")).toBeNull();
    expect(first.get("cursor")).toBeNull();
    expect(first.get("limit")).toBeNull();
    // The first response is not followed by a probe for the next page.
    await page.waitForTimeout(250);
    expect(searches).toHaveLength(1);

    await page.getByRole("button", { name: "第 3 页" }).click();
    await expect(page.locator('.search-pagination [aria-current="page"]')).toHaveText("3");
    await expect.poll(() => searches.length).toBe(2);
    const searchId = searches[1].searchParams.get("searchId");
    expect(searchId).toMatch(uuidPattern);
    expect(searches[1].searchParams.get("page")).toBe("3");
    expect(searches[1].searchParams.get("cursor")).toBeNull();
    expect(searches[1].searchParams.get("limit")).toBeNull();

    await page.getByRole("button", { name: "第 5 页" }).click();
    await expect(page.locator('.search-pagination [aria-current="page"]')).toHaveText("5");
    await expect.poll(() => searches.length).toBe(3);
    expect(searches[2].searchParams.get("page")).toBe("5");
    expect(searches[2].searchParams.get("searchId")).toBe(searchId);
    expect(searches.map((url) => url.pathname)).toEqual([endpoint, endpoint, endpoint]);
  });

  test(`${signedIn ? "signed-in" : "anonymous"} follows a new id after an index update and rechecks an earlier page`, async ({
    page,
  }) => {
    const account = createAccountDouble();
    if (signedIn) account.signInAs("student@example.test");
    await account.attach(page);
    const discovery = createDiscoveryDouble({ catalogue: cataloguePages(65) });
    await discovery.attach(page);
    const searches = collectCourseSearches(page);
    const endpoint = signedIn ? "/api/v1/courses" : "/api/v1/public/courses";

    await page.goto(keywordUrl);
    const cards = page.locator(".course-card");
    await expect(cards).toHaveCount(12);
    await expect(page.locator(".search-summary")).toContainText("可翻 65 门课程");
    await expect.poll(() => searches.length).toBe(1);
    expect(searches[0].searchParams.get("searchId")).toBeNull();

    // The index update replaces the ranking behind the live id. The next page still sends that id,
    // receives a new id with the new total and items, and must keep the response it just rendered.
    discovery.reindex(
      cataloguePages(30).map((item, index) => ({
        ...item,
        name: `${pagedKeyword}新版 ${index + 1}`,
      })),
    );
    await page.getByRole("button", { name: "第 2 页" }).click();
    await expect(page.locator('.search-pagination [aria-current="page"]')).toHaveText("2");
    await expect(page.locator(".search-summary")).toContainText("可翻 30 门课程");
    await expect(page.locator(".course-card-title").first()).toHaveText("应用统计新版 13");
    await expect.poll(() => searches.length).toBe(2);
    const previousId = searches[1].searchParams.get("searchId");
    expect(previousId).toMatch(uuidPattern);
    expect(searches[1].searchParams.get("page")).toBe("2");
    // The rotated id is adopted without repeating page two or prefetching another page.
    await page.waitForTimeout(250);
    expect(searches).toHaveLength(2);

    // Back to a page seen before the update: it asks the server again with the new id instead of
    // reusing the old page, and the changed id does not cause a second request for page two.
    await page.getByRole("button", { name: "第 1 页" }).click();
    await expect(page.locator('.search-pagination [aria-current="page"]')).toHaveText("1");
    await expect(page.locator(".course-card-title").first()).toHaveText("应用统计新版 1");
    await expect.poll(() => searches.length).toBe(3);
    await page.waitForTimeout(250);
    expect(searches).toHaveLength(3);
    expect(searches.map((url) => url.pathname)).toEqual([endpoint, endpoint, endpoint]);
    expect(searches[2].searchParams.get("page")).toBe("1");
    expect(searches[2].searchParams.get("searchId")).toMatch(uuidPattern);
    expect(searches[2].searchParams.get("searchId")).not.toBe(previousId);
    expect(searches[2].searchParams.get("searchId")).toBe(discovery.latestSearchId());
    expect(searches[2].searchParams.get("cursor")).toBeNull();
    expect(searches[2].searchParams.get("limit")).toBeNull();
  });

  test(`${signedIn ? "signed-in" : "anonymous"} rebuilds an expired snapshot on the requested page and keeps its new id`, async ({
    page,
  }) => {
    const account = createAccountDouble();
    if (signedIn) account.signInAs("student@example.test");
    await account.attach(page);
    const discovery = createDiscoveryDouble({ catalogue: cataloguePages(65) });
    await discovery.attach(page);
    const searches = collectCourseSearches(page);
    const endpoint = signedIn ? "/api/v1/courses" : "/api/v1/public/courses";

    await page.goto(keywordUrl);
    const cards = page.locator(".course-card");
    const currentPage = page.locator('.search-pagination [aria-current="page"]');
    await expect(cards).toHaveCount(12);
    await page.getByRole("button", { name: "下一页" }).click();
    await expect(currentPage).toHaveText("2");
    await expect.poll(() => searches.length).toBe(2);
    const expiredId = searches[1].searchParams.get("searchId");
    expect(expiredId).toMatch(uuidPattern);

    discovery.expireSearches();
    await page.getByRole("button", { name: "下一页" }).click();
    await expect(currentPage).toHaveText("3");
    await expect(cards).toHaveCount(12);
    await expect(page.locator(".course-card-title").first()).toHaveText("应用统计专题 25");
    await expect.poll(() => searches.length).toBe(3);
    // The expired id is sent once. Its response rebuilds the ranking for the same scope and
    // returns page three under a new id, which is adopted without another request.
    expect(searches[2].pathname).toBe(endpoint);
    expect(searches[2].searchParams.get("searchId")).toBe(expiredId);
    expect(searches[2].searchParams.get("page")).toBe("3");
    await page.waitForTimeout(250);
    expect(searches).toHaveLength(3);
    expect(page.getByRole("button", { name: "重新搜索" })).toHaveCount(0);
    const rebuiltId = discovery.latestSearchId();
    expect(rebuiltId).toMatch(uuidPattern);
    expect(rebuiltId).not.toBe(expiredId);

    // The next page continues with the rebuilt id instead of asking for page three again.
    await page.getByRole("button", { name: "下一页" }).click();
    await expect(currentPage).toHaveText("4");
    await expect.poll(() => searches.length).toBe(4);
    await expect(page.locator(".course-card-title").first()).toHaveText("应用统计专题 37");
    expect(searches[3].searchParams.get("page")).toBe("4");
    expect(searches[3].searchParams.get("searchId")).toBe(rebuiltId);
    await page.waitForTimeout(250);
    expect(searches).toHaveLength(4);
  });

  test(`${signedIn ? "signed-in" : "anonymous"} rejects an invalid snapshot id with 410`, async ({
    page,
  }) => {
    const account = createAccountDouble();
    if (signedIn) account.signInAs("student@example.test");
    await account.attach(page);
    const discovery = createDiscoveryDouble({ catalogue: cataloguePages(65) });
    await discovery.attach(page);
    const searches = collectCourseSearches(page);

    await page.goto(keywordUrl);
    const cards = page.locator(".course-card");
    await expect(cards).toHaveCount(12);
    await page.getByRole("button", { name: "下一页" }).click();
    await expect(page.locator('.search-pagination [aria-current="page"]')).toHaveText("2");
    await expect.poll(() => searches.length).toBe(2);
    const invalidId = searches[1].searchParams.get("searchId");
    expect(invalidId).toMatch(uuidPattern);

    // Forgetting the id, unlike expiring its ranking, leaves nothing to rebuild from.
    discovery.invalidateSearches();
    await page.getByRole("button", { name: "下一页" }).click();
    await expect(page.getByText("搜索结果已失效，请重新搜索")).toBeVisible();
    await expect(page.getByRole("button", { name: "重新搜索" })).toBeVisible();
    await expect.poll(() => searches.length).toBe(3);
    expect(searches[2].searchParams.get("searchId")).toBe(invalidId);
    await page.waitForTimeout(250);
    // A 410 is not retried silently with a new snapshot.
    expect(searches).toHaveLength(3);

    await page.getByRole("button", { name: "重新搜索" }).click();
    await expect(cards).toHaveCount(12);
    await expect(page.locator('.search-pagination [aria-current="page"]')).toHaveText("1");
    await expect.poll(() => searches.length).toBe(4);
    expect(searches[3].searchParams.get("searchId")).toBeNull();
    expect(searches[3].searchParams.get("page")).toBe("1");
    expect(searches[3].searchParams.get("size")).toBe("12");
    expect(searches[3].searchParams.get("cursor")).toBeNull();
    expect(searches[3].searchParams.get("limit")).toBeNull();
  });
}

test("a failed keyword request retries with the same snapshot id", async ({ page }) => {
  const account = createAccountDouble();
  await account.attach(page);
  const discovery = createDiscoveryDouble({ catalogue: cataloguePages(65) });
  await discovery.attach(page);
  const searches = collectCourseSearches(page);

  await page.goto(keywordUrl);
  const cards = page.locator(".course-card");
  await expect(cards).toHaveCount(12);
  await page.getByRole("button", { name: "下一页" }).click();
  await expect.poll(() => searches.length).toBe(2);
  const searchId = searches[1].searchParams.get("searchId");
  expect(searchId).toMatch(uuidPattern);

  discovery.failSearch();
  await page.getByRole("button", { name: "下一页" }).click();
  await expect(page.getByRole("alert")).toContainText("暂时无法加载课程");
  await expect.poll(() => searches.length).toBe(3);
  expect(searches[2].searchParams.get("searchId")).toBe(searchId);
  await page.waitForTimeout(250);
  expect(searches).toHaveLength(3);

  discovery.clearFailures();
  await page.getByRole("alert").getByRole("button", { name: "重试" }).click();
  await expect(cards).toHaveCount(12);
  await expect.poll(() => searches.length).toBe(4);
  expect(searches[3].searchParams.get("searchId")).toBe(searchId);
  expect(searches[3].searchParams.get("page")).toBe("3");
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
  expect(searches[0].searchParams.get("cursor")).toBeNull();
  expect(searches[0].searchParams.get("limit")).toBe("12");
  expect(searches[0].searchParams.get("page")).toBeNull();
  expect(searches[0].searchParams.get("size")).toBeNull();
  expect(searches[0].searchParams.get("searchId")).toBeNull();

  await nav.getByRole("button", { name: "第 2 页" }).click();
  await expect(numbers).toHaveText(["1", "2", "3"]);
  await expect.poll(() => searches.length).toBe(2);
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
    expect(search.searchParams.get("page")).toBeNull();
    expect(search.searchParams.get("size")).toBeNull();
    expect(search.searchParams.get("searchId")).toBeNull();
  }
});

test("a signed-in directory keeps page and size and never sends a search id", async ({ page }) => {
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
  expect(searches[0].searchParams.get("page")).toBe("1");
  expect(searches[0].searchParams.get("size")).toBe("12");
  expect(searches[0].searchParams.get("searchId")).toBeNull();
  expect(searches[0].searchParams.get("cursor")).toBeNull();
  expect(searches[0].searchParams.get("limit")).toBeNull();

  await page.getByRole("button", { name: "第 3 页" }).click();
  await expect(page.locator('.search-pagination [aria-current="page"]')).toHaveText("3");
  await expect.poll(() => searches.length).toBe(2);
  expect(searches[1].searchParams.get("page")).toBe("3");
  expect(searches[1].searchParams.get("size")).toBe("12");
  expect(searches[1].searchParams.get("searchId")).toBeNull();
});

test("a session change starts a fresh keyword snapshot on the matching endpoint", async ({
  page,
}) => {
  const account = createAccountDouble();
  await account.attach(page);
  const discovery = createDiscoveryDouble({ catalogue: cataloguePages(65) });
  await discovery.attach(page);
  const searches = collectCourseSearches(page);

  await page.goto(keywordUrl);
  await expect(page.locator(".course-card")).toHaveCount(12);
  await page.getByRole("button", { name: "下一页" }).click();
  await expect.poll(() => searches.length).toBe(2);
  const anonymousId = searches[1].searchParams.get("searchId");
  expect(anonymousId).toMatch(uuidPattern);

  await page.goto("/login");
  await page.getByLabel("邮箱").fill("student@example.test");
  await page.getByLabel("密码").fill("mock-pass-1234");
  await page.getByRole("button", { name: "登录", exact: true }).click();
  await expect(page.getByRole("heading", { name: "学习空间", level: 1 })).toBeVisible();
  await page.goto(keywordUrl);
  await expect(page.locator(".course-card")).toHaveCount(12);
  await expect.poll(() => searches.length).toBe(3);
  expect(searches[2].pathname).toBe("/api/v1/courses");
  expect(searches[2].searchParams.get("searchId")).toBeNull();

  await signOut(page, "示例学生");
  await page.goto(keywordUrl);
  await expect(page.locator(".course-card")).toHaveCount(12);
  await expect.poll(() => searches.length).toBe(4);
  expect(searches[3].pathname).toBe("/api/v1/public/courses");
  expect(searches[3].searchParams.get("searchId")).toBeNull();
});
