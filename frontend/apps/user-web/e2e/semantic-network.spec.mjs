import { mkdir } from "node:fs/promises";
import { join } from "node:path";
import { expect, test } from "@playwright/test";
import { expectBackHeading } from "../../../e2e/support/back-heading.mjs";
import { createAccountDouble } from "./support/fake-account-api.mjs";
import { createDiscoveryDouble } from "./support/fake-discovery-api.mjs";
import { createReadingDouble, READING_IDS } from "./support/fake-reading-api.mjs";
import { createRecentLearningDouble } from "./support/fake-recent-learning.mjs";
import { courses, createSemanticDouble, sections } from "./support/fake-semantic-api.mjs";

async function setup(page, signedIn = true) {
  const account = createAccountDouble();
  if (signedIn) account.signInAs("student@example.test");
  const semantic = createSemanticDouble();
  await account.attach(page);
  await createDiscoveryDouble().attach(page);
  await createReadingDouble().attach(page);
  await createRecentLearningDouble().attach(page);
  await semantic.attach(page);
  return semantic.state;
}

async function capture(page, name) {
  const directory = process.env.SEMANTIC_SCREENSHOT_DIR;
  if (!directory) return;
  await mkdir(directory, { recursive: true });
  await page.locator("body").evaluate(async () => {
    window.scrollTo(0, 0);
    await document.fonts.ready;
    await new Promise(requestAnimationFrame);
  });
  await page.screenshot({
    path: join(directory, `${name}.png`),
    fullPage: !["network-mobile-node-detail", "navigation-mobile-network-link"].includes(name),
    animations: "disabled",
  });
}

const graph = (page) => page.getByRole("img", { name: "课程和章节关系图" });
const inspector = (page) => page.getByRole("complementary", { name: "节点与详情" });
const scope = (courseId, sectionId) =>
  `/semantic-network?courseId=${courseId}${sectionId ? `&sectionId=${sectionId}` : ""}`;

async function enableNodeList(page) {
  const summary = inspector(page).getByText("节点列表", { exact: false });
  await summary.click();
  return inspector(page).locator(".semantic-node-groups");
}

test("recommendations hide when empty and fail independently, then recover with updating results", async ({
  page,
}) => {
  const state = await setup(page);
  await page.setViewportSize({ width: 1440, height: 1100 });
  const recommendations = page.getByRole("region", { name: "为你推荐" });
  state.availability = "EMPTY";
  await page.goto("/dashboard");
  await expect(page.getByRole("heading", { name: "发现课程" })).toBeVisible();
  await expect(recommendations).toHaveCount(0);
  await capture(page, "dashboard-cold-start");

  state.availability = "READY";
  state.failRecommendation = true;
  await page.reload();
  await expect(recommendations.getByRole("alert")).toBeVisible();
  await expect(page.getByRole("heading", { name: "最近浏览" })).toBeVisible();
  await capture(page, "dashboard-recommendation-failure");
  state.failRecommendation = false;
  await recommendations.getByRole("button", { name: "重试推荐" }).click();
  await expect(recommendations.getByRole("listitem")).toHaveCount(4);
  await expect(recommendations.getByText("与「1.2 第一个概念」相关")).toBeVisible();
  await expect(recommendations.getByRole("link", { name: /数据库系统/ })).toHaveAttribute(
    "href",
    `/courses/${courses[1].courseId}`,
  );
  await capture(page, "dashboard-recommendation-ready");

  state.availability = "UPDATING";
  await page.reload();
  await expect(recommendations.getByRole("status")).toContainText("后台更新中");
  await expect(recommendations.getByRole("listitem")).toHaveCount(4);
  await capture(page, "dashboard-recommendation-updating");
  expect(state.requests.every(({ method }) => method === "GET")).toBe(true);
});

test("desktop opens the course network, expands and collapses chapters, and searches across courses", async ({
  page,
}) => {
  const state = await setup(page);
  await page.setViewportSize({ width: 1440, height: 970 });
  const errors = [];
  page.on("pageerror", (error) => errors.push(error.message));
  await page.goto("/dashboard");
  await page.getByRole("button", { name: "探索" }).click();
  await expect(page.getByRole("link", { name: "知识网络" })).toBeVisible();
  await capture(page, "navigation-desktop-network-link");
  await page.getByRole("link", { name: "知识网络" }).click();
  await expect(graph(page).locator("canvas").last()).toBeAttached();
  await expect(page.getByRole("button", { name: "课程网络" })).toHaveAttribute(
    "aria-pressed",
    "true",
  );
  await capture(page, "network-desktop-courses");
  const list = await enableNodeList(page);
  const pick = list.getByRole("button", { name: "数据结构示例课" });
  await pick.focus();
  await pick.press("Enter");
  await expect(inspector(page).getByRole("heading", { name: "数据结构示例课" })).toBeVisible();
  await inspector(page).getByRole("button", { name: "展开章节" }).click();
  const concept = list.getByRole("button", { name: "1.2 第一个概念" });
  await expect(concept).toBeVisible();
  await concept.click();
  await expect(inspector(page).getByRole("button", { name: /B 树与索引.*跨课关联/ })).toBeVisible();
  await expect(inspector(page).getByRole("link", { name: "打开正文" })).toHaveAttribute(
    "href",
    `/courses/${READING_IDS.courseId}/sections/${READING_IDS.sections.concept}`,
  );
  await inspector(page).evaluate((panel) => panel.scrollTo(0, 0));
  await capture(page, "network-desktop-cross-course-expansion");
  await inspector(page)
    .getByRole("button", { name: /B 树与索引.*跨课关联/ })
    .click();
  await expect(inspector(page).getByRole("heading", { name: "B 树与索引" })).toBeVisible();
  await inspector(page)
    .getByRole("button", { name: /数据库系统.*结构归属/ })
    .click();
  await inspector(page).getByRole("button", { name: "展开章节" }).click();
  await expect(list.getByRole("button", { name: "事务隔离" })).toBeVisible();
  await inspector(page).getByRole("button", { name: "收起章节" }).click();
  await expect(list.getByRole("button", { name: "事务隔离" })).toHaveCount(0);
  await concept.click();
  await page.getByLabel("跨课关联", { exact: true }).uncheck();
  await expect(inspector(page).getByRole("button", { name: /B 树与索引.*跨课关联/ })).toHaveCount(
    0,
  );
  await page.getByLabel("跨课关联", { exact: true }).check();
  const afterExpansion = state.requests.length;
  await page.getByRole("slider").fill("0.96");
  await expect(inspector(page).getByRole("button", { name: /B 树与索引.*跨课关联/ })).toHaveCount(
    0,
  );
  expect(state.requests).toHaveLength(afterExpansion);

  await page.getByRole("searchbox", { name: "搜索课程或章节" }).fill("事务隔离");
  const results = page.getByRole("region", { name: "标题搜索结果" });
  await expect(results.getByRole("button", { name: /事务隔离/ })).toBeVisible();
  await capture(page, "network-desktop-search");
  await results.getByRole("button", { name: /事务隔离/ }).click();
  await expect(page).toHaveURL(scope(courses[1].courseId, sections[6].sectionId));
  await expect(inspector(page).getByRole("heading", { name: "事务隔离" })).toBeVisible();
  await expect(page.getByRole("button", { name: "章节网络" })).toHaveAttribute(
    "aria-pressed",
    "true",
  );
  await page.getByRole("button", { name: "适应画布" }).click();
  await capture(page, "network-desktop-chapters");
  await page.getByRole("button", { name: "全屏", exact: true }).click();
  await expect(page.getByRole("button", { name: "退出全屏" })).toBeVisible();
  await page.getByRole("button", { name: "退出全屏" }).click();
  expect(errors).toEqual([]);
});

test("projection changes reload the first page and clear an expansion; pagination stays pinned", async ({
  page,
}) => {
  const state = await setup(page);
  state.withPagination = true;
  state.graphAvailability = "UPDATING";
  await page.goto("/semantic-network");
  await expect(graph(page)).toBeVisible();
  await expect(page.getByRole("status").filter({ hasText: "后台更新中" })).toBeVisible();
  const list = await enableNodeList(page);
  await page.getByRole("button", { name: "加载更多节点" }).click();
  await expect(list.getByRole("button", { name: "并行计算" })).toBeVisible();
  const pageRequest = state.requests.find(
    ({ url }) => url.searchParams.get("cursor") === "second-page",
  );
  expect(pageRequest.url.searchParams.get("projectionId")).toBeTruthy();

  state.changedOnExpand = true;
  await list.getByRole("button", { name: "数据结构示例课" }).click();
  await inspector(page).getByRole("button", { name: "展开章节" }).click();
  await expect(
    page.getByRole("status").filter({ hasText: "已切换到更新后的知识网络" }),
  ).toBeVisible();
  await expect(inspector(page).getByRole("link", { name: "打开课程" })).toHaveCount(0);
  await capture(page, "network-projection-updated");
  const last = state.requests.at(-1).url;
  expect(last.pathname).toBe("/api/v1/semantic-network");
  expect(last.searchParams.has("projectionId")).toBe(false);
});

test("mobile supports title focus, a collapsible filter panel and bottom details without overflow", async ({
  page,
}) => {
  await setup(page);
  await page.setViewportSize({ width: 390, height: 844 });
  await page.goto("/dashboard");
  await expect(page.getByRole("region", { name: "为你推荐" }).getByRole("listitem")).toHaveCount(4);
  await capture(page, "dashboard-mobile-recommendation");
  await page.getByRole("button", { name: "打开导航" }).click();
  await page.getByText("探索课程", { exact: true }).click();
  await expect(page.getByRole("link", { name: "知识网络" })).toBeVisible();
  await capture(page, "navigation-mobile-network-link");
  await page.getByRole("link", { name: "知识网络" }).click();
  await expect(page).toHaveURL("/semantic-network");
  await page.goto(scope(READING_IDS.courseId));
  await expect(graph(page)).toBeVisible();
  await expect(page.getByText("图谱筛选")).toBeVisible();
  await capture(page, "network-mobile-chapters");
  await page.getByText("图谱筛选").click();
  await expect(page.getByLabel("关联强度")).toBeVisible();
  await capture(page, "network-mobile-filters");
  await page.getByText("图谱筛选").click();
  const list = await enableNodeList(page);
  await list.getByRole("button", { name: "1.2 第一个概念" }).click();
  await expect(inspector(page).getByRole("heading", { name: "1.2 第一个概念" })).toBeVisible();
  await inspector(page).getByText("节点列表", { exact: false }).click();
  await inspector(page).evaluate((panel) => panel.scrollTo(0, 0));
  await capture(page, "network-mobile-node-detail");
  await inspector(page).getByRole("button", { name: "关闭节点详情" }).click();
  await expect(inspector(page).getByRole("link", { name: "打开正文" })).toHaveCount(0);
  for (const width of [320, 390, 768, 1280, 1920]) {
    await page.setViewportSize({ width, height: 844 });
    expect(await page.locator("body").evaluate((body) => body.scrollWidth)).toBeLessThanOrEqual(
      width,
    );
  }
});

test("an empty catalogue shows a stable empty state", async ({ page }) => {
  const state = await setup(page);
  state.graphAvailability = "EMPTY";
  await page.goto("/semantic-network");
  const back = await expectBackHeading(page, "返回课程目录", "暂无可浏览的知识网络");
  await expect(back).toHaveAttribute("href", "/courses");
  await expect(page.getByRole("heading", { name: "知识网络正在准备" })).toHaveCount(0);
  await expect(graph(page)).toHaveCount(0);
  await capture(page, "network-empty");
});

test("a first projection in progress explains when to return", async ({ page }) => {
  const state = await setup(page);
  state.emptyGraph = true;
  state.graphAvailability = "UPDATING";
  await page.goto(scope(READING_IDS.courseId));
  const status = page.getByRole("status").filter({ hasText: "知识网络正在准备" });
  await expect(status).toContainText("正在计算课程关系，稍后可返回查看。");
  const back = await expectBackHeading(page, "返回课程", "知识网络正在准备");
  await expect(back).toHaveAttribute("href", `/courses/${READING_IDS.courseId}`);
  await expect(page.getByRole("heading", { name: "暂无可浏览的知识网络" })).toHaveCount(0);
  await expect(graph(page)).toHaveCount(0);
  await capture(page, "network-updating-without-graph");
  await back.click();
  await expect(page).toHaveURL(`/courses/${READING_IDS.courseId}`);
});

test("a failed first projection exposes a read retry and recovers", async ({ page }) => {
  const state = await setup(page);
  state.failGraph = 503;
  await page.goto(scope(READING_IDS.courseId));
  await expect(page.getByRole("alert")).toContainText("暂时无法读取知识网络");
  const back = await expectBackHeading(page, "返回课程", "暂时无法读取知识网络");
  await expect(back).toHaveAttribute("href", `/courses/${READING_IDS.courseId}`);
  await expect(page.getByRole("heading", { name: "知识网络正在准备" })).toHaveCount(0);
  await expect(page.getByRole("heading", { name: "暂无可浏览的知识网络" })).toHaveCount(0);
  await expect(graph(page)).toHaveCount(0);
  await capture(page, "network-failed-without-graph");

  const requestsBeforeRetry = state.requests.length;
  state.failGraph = 0;
  await page.getByRole("button", { name: "重试知识网络" }).click();
  await expect(graph(page)).toBeVisible();
  const retry = state.requests.slice(requestsBeforeRetry);
  expect(retry.map(({ method, url }) => [method, url.pathname])).toEqual([
    ["GET", `/api/v1/courses/${READING_IDS.courseId}/semantic-network`],
  ]);
});

test("inaccessible graph states return to the safe catalogue", async ({ page }) => {
  const state = await setup(page);
  state.failGraph = 404;
  await page.goto(scope(READING_IDS.courseId));
  const back = await expectBackHeading(page, "返回课程目录", "无法访问此知识网络");
  await expect(back).toHaveAttribute("href", "/courses");
  await expect(page.getByRole("link", { name: "返回课程", exact: true })).toHaveCount(0);
  await capture(page, "network-inaccessible");
  state.failGraph = 403;
  await page.reload();
  await expect(page.getByRole("heading", { name: "无法访问此知识网络" })).toBeVisible();
  await expect(graph(page)).toHaveCount(0);
  await back.click();
  await expect(page).toHaveURL("/courses");
});

test("anonymous network deep links preserve the section on sign-in; reading entry matches each route", async ({
  page,
}) => {
  const state = await setup(page, false);
  const { courseId, sections: reading } = READING_IDS;
  const requested = scope(courseId, reading.concept);
  await page.goto(requested);
  await expect(page.getByRole("heading", { name: "登录", level: 1 })).toBeVisible();
  expect(state.requests).toHaveLength(0);
  await page.getByLabel("邮箱").fill("student@example.test");
  await page.getByLabel("密码").fill("mock-pass-1234");
  await page.getByRole("button", { name: "登录", exact: true }).click();
  await expect(page).toHaveURL(requested);
  await expect(inspector(page).getByRole("heading", { name: "1.2 第一个概念" })).toBeVisible();

  await page.goto(`/courses/${courseId}`);
  const link = page.getByRole("link", { name: "知识网络" });
  await expect(link).toHaveAttribute("href", scope(courseId));
  await capture(page, "reading-course-network-entry");
  await page.goto(`/courses/${courseId}/sections/${reading.concept}`);
  await expect(link).toHaveAttribute("href", requested);
  await capture(page, "reading-section-network-entry");
});

test("each initial loading state stays local until its read finishes", async ({ page }) => {
  await setup(page);
  const recommendation = Promise.withResolvers();
  const network = Promise.withResolvers();
  await page.route("**/api/v1/me/recommendations?*", async (route) => {
    await recommendation.promise;
    await route.fallback();
  });
  await page.route("**/api/v1/semantic-network?*", async (route) => {
    await network.promise;
    await route.fallback();
  });
  await page.goto("/dashboard");
  await expect(page.getByRole("status", { name: "正在读取推荐课程" })).toBeVisible();
  await expect(page.getByRole("heading", { name: "继续学习" })).toBeVisible();
  await expect(page.getByRole("heading", { name: "最近浏览" })).toBeVisible();
  await capture(page, "dashboard-recommendation-loading");
  recommendation.resolve();
  await expect(page.getByRole("region", { name: "为你推荐" }).getByRole("listitem")).toHaveCount(4);
  await page.goto("/semantic-network");
  await expect(page.getByRole("status").filter({ hasText: "正在读取知识网络" })).toBeVisible();
  await capture(page, "network-loading");
  network.resolve();
  await expect(graph(page)).toBeVisible();
});
