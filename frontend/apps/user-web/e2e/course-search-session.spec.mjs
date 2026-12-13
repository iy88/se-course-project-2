import { expect, test } from "@playwright/test";
import { createAccountDouble } from "./support/fake-account-api.mjs";
import {
  createDiscoveryDouble,
  pagedCatalogue,
  pagedKeyword,
} from "./support/fake-discovery-api.mjs";
import { collectCourseSearches } from "./support/course-search.mjs";
import { signOut } from "./support/session.mjs";

const computerScience = "00000000-0000-4000-8000-000000001001";
for (const [visitor, endpoint, position] of [
  ["an anonymous", "/api/v1/public/courses", "cursor"],
  ["a signed-in", "/api/v1/courses", "page"],
]) {
  test(`${visitor} filter change starts at the first page and sends no previous ${position}`, async ({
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
    expect(searches[1].searchParams.get(position)).toBe(position === "page" ? "2" : "12");

    await page.getByRole("button", { name: "计算机科学", exact: true }).click();
    await expect(page.getByText("没有找到符合条件的课程。")).toBeVisible();
    await page.waitForTimeout(300);
    // The new filter sends exactly one request, and it starts at the first page.
    expect(
      searches
        .slice(2)
        .map((url) => [url.searchParams.get("categoryId"), url.searchParams.get(position)]),
    ).toEqual([[computerScience, position === "page" ? "1" : null]]);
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
