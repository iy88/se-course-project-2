import { expect, test } from "@playwright/test";
import { createAccountDouble } from "./support/fake-account-api.mjs";
import {
  createDiscoveryDouble,
  cataloguePages,
  pagedCatalogue,
  pagedKeyword,
} from "./support/fake-discovery-api.mjs";
import { collectCourseSearches } from "./support/course-search.mjs";
import { signOut } from "./support/session.mjs";

const computerScience = "00000000-0000-4000-8000-000000001001";
for (const [visitor, endpoint] of [
  ["an anonymous", "/api/v1/public/courses"],
  ["a signed-in", "/api/v1/courses"],
]) {
  test(`${visitor} filter change starts at the first page with the original keyword`, async ({
    page,
  }) => {
    const account = createAccountDouble();
    if (visitor === "a signed-in") account.signInAs("student@example.test");
    await account.attach(page);
    await createDiscoveryDouble({ catalogue: pagedCatalogue }).attach(page);
    const searches = collectCourseSearches(page);

    await page.goto(`/courses?keyword=${encodeURIComponent(pagedKeyword)}`);
    await expect(page.locator(".course-card")).toHaveCount(12);
    await page.getByRole("button", { name: "下一页" }).click();
    await expect(page.locator(".course-card")).toHaveCount(2);
    expect(searches.map((url) => url.pathname)).toEqual([endpoint, endpoint]);
    expect([...searches[0].searchParams.keys()].sort()).toEqual(["keyword", "page", "size"]);
    expect(searches[0].searchParams.get("keyword")).toBe(pagedKeyword);
    expect(searches[0].searchParams.get("page")).toBe("1");
    expect(searches[0].searchParams.get("size")).toBe("12");
    expect(searches[1].searchParams.get("keyword")).toBe(pagedKeyword);
    expect(searches[1].searchParams.get("page")).toBe("2");
    expect(searches[0].sentIndexVersion).toBeUndefined();
    expect(searches[1].sentIndexVersion).toBe("gtest:1");

    await page.getByRole("button", { name: "计算机科学", exact: true }).click();
    await expect(page.getByText("没有找到符合条件的课程。")).toBeVisible();
    await page.waitForTimeout(300);
    // The new filter sends exactly one first-page request with the same keyword.
    const filterChange = searches.slice(2);
    expect(filterChange).toHaveLength(1);
    expect(filterChange[0].pathname).toBe(endpoint);
    expect([...filterChange[0].searchParams.keys()].sort()).toEqual([
      "categoryId",
      "keyword",
      "page",
      "size",
    ]);
    expect(filterChange[0].searchParams.get("categoryId")).toBe(computerScience);
    expect(filterChange[0].searchParams.get("keyword")).toBe(pagedKeyword);
    expect(filterChange[0].searchParams.get("page")).toBe("1");
    expect(filterChange[0].searchParams.get("size")).toBe("12");
    // The new filter scope has no successful version yet.
    expect(filterChange[0].sentIndexVersion).toBeUndefined();
  });
}

test("a search result belongs to one session and is requested again for the next", async ({
  page,
}) => {
  const account = createAccountDouble();
  await account.attach(page);
  await createDiscoveryDouble().attach(page);
  const searches = collectCourseSearches(page);
  const sent = (endpoint) => searches.filter((url) => url.pathname === endpoint).length;

  await page.goto("/");
  await signIn(page, "student@example.test");
  await searchFromExplore(page, "资料");
  await expect(page.getByText("讲义中的关键段落").first()).toBeVisible();
  await expect(page.locator(".course-card")).toHaveCount(5);
  expect(sent("/api/v1/courses")).toBe(2);

  // The same page as an anonymous visitor shows the public answer, not the signed-in one.
  await signOut(page, "示例学生");
  await expect(page.getByRole("heading", { name: "选一门课，开始学", level: 1 })).toBeVisible();
  await searchFromExplore(page, "资料");
  await expect(page.locator(".course-card")).toHaveCount(5);
  await expect(page.getByText("讲义中的关键段落")).toHaveCount(0);
  await expect(page.locator(".search-summary")).toContainText("（公开结果）");
  expect(sent("/api/v1/public/courses")).toBe(2);
  expect(sent("/api/v1/courses")).toBe(2);

  // Another account in the same tab sends the same search again instead of reusing the answer.
  await signIn(page, "teacher@example.test");
  await searchFromExplore(page, "资料");
  await expect(page.getByText("讲义中的关键段落").first()).toBeVisible();
  await expect(page.locator(".course-card")).toHaveCount(5);
  expect(sent("/api/v1/courses")).toBe(4);
});

test("a session replaced in another tab drops the data of the previous session", async ({
  context,
}) => {
  const first = await context.newPage();
  const second = await context.newPage();
  const account = createAccountDouble();
  await account.attach(first);
  await account.attach(second);
  account.signInAs("teacher@example.test");
  const applications = [];
  first.on("request", (request) => {
    if (new URL(request.url()).pathname === "/api/v1/account/teacher-applications") {
      applications.push(request);
    }
  });

  await first.goto("/teacher-qualification-applications");
  await expect(first.getByRole("heading", { name: "教师资格", level: 1 })).toBeVisible();
  await expect.poll(() => applications.length).toBe(1);

  await second.goto("/");

  // A sign-in replaces the server session without a sign-out that the first tab would see.
  account.signInAs("teacher@example.test");
  await second.evaluate((issuedAt) => {
    const channel = new BroadcastChannel("p2-identity");
    channel.postMessage({ type: "signed-in", issuedAt });
    channel.close();
  }, account.state.issuedAt);

  // The first tab keeps the account but loads the list again for the new session.
  await expect(first.getByRole("button", { name: "账号菜单：示例教师" })).toBeVisible();
  await expect.poll(() => applications.length).toBe(2);
});

async function signIn(page, email) {
  await page.getByRole("link", { name: "登录", exact: true }).click();
  await page.getByLabel("邮箱").fill(email);
  await page.getByLabel("密码").fill("mock-pass-1234");
  await page.getByRole("button", { name: "登录", exact: true }).click();
  await expect(page.getByRole("heading", { name: "学习空间", level: 1 })).toBeVisible();
}

/** Opens the course catalogue through the site navigation, then searches, so the tab stays alive. */
async function searchFromExplore(page, keyword) {
  await page.getByRole("button", { name: "探索" }).click();
  await page.locator(".explore-panel").getByRole("link", { name: "浏览全部课程" }).click();
  await page.locator("#course-search-input").fill(keyword);
  await page.locator(".course-search-form").getByRole("button", { name: "搜索" }).click();
}

for (const signedIn of [true, false]) {
  test(`course page shortcuts and arrows for ${signedIn ? "members" : "visitors"}`, async ({
    page,
  }) => {
    const account = createAccountDouble();
    if (signedIn) account.signInAs("student@example.test");
    await account.attach(page);
    const catalogue = cataloguePages(65);
    catalogue[24].name += "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789";
    await createDiscoveryDouble({ catalogue }).attach(page);
    await page.goto(`/courses?keyword=${encodeURIComponent(pagedKeyword)}`);
    const nav = page.getByRole("navigation", { name: "课程分页" });
    const numbers = nav.locator("button:not(:has(svg))");
    const current = nav.locator('[aria-current="page"]');
    const previous = nav.getByRole("button", { name: "上一页" });
    const next = nav.getByRole("button", { name: "下一页" });
    await expect(previous).toBeDisabled();
    await expect(nav.locator("svg")).toHaveCount(2);
    await expect(numbers).toHaveText(["1", "2", "3"]);
    await nav.getByRole("button", { name: "第 3 页" }).click();
    await expect(current).toHaveText("3");
    await expect(numbers).toHaveText(["1", "2", "3", "4", "5"]);
    await expect(page.locator(".course-card-title").first()).toHaveText(catalogue[24].name);
    for (const width of [320, 390]) {
      await page.setViewportSize({ width, height: 844 });
      const cards = page.locator(".course-card");
      await expect
        .poll(async () =>
          cards.evaluateAll(
            ([a, b, c]) =>
              a.offsetTop === b.offsetTop &&
              b.offsetLeft > a.offsetLeft &&
              c.offsetTop > a.offsetTop,
          ),
        )
        .toBe(true);
      expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(
        width,
      );
      expect(await nav.evaluate((el) => el.scrollWidth <= el.clientWidth)).toBe(true);
    }
    await nav.getByRole("button", { name: "第 5 页" }).click();
    await expect(numbers).toHaveText(["3", "4", "5", "6"]);
    await next.click();
    await expect(current).toHaveText("6");
    await expect(page.locator(".course-card")).toHaveCount(5);
    await expect(next).toBeDisabled();
    await previous.click();
    await expect(current).toHaveText("5");
    await nav.getByRole("button", { name: "第 3 页" }).click();
    await expect(page.locator(".course-card-title").first()).toHaveText(catalogue[24].name);
  });
}
