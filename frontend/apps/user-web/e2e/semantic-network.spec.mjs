import { mkdir } from "node:fs/promises";
import { join } from "node:path";
import { expect, test } from "@playwright/test";
import { expectBackHeading } from "../../../e2e/support/back-heading.mjs";
import { createAccountDouble } from "./support/fake-account-api.mjs";
import { createDiscoveryDouble } from "./support/fake-discovery-api.mjs";
import { createReadingDouble, READING_IDS } from "./support/fake-reading-api.mjs";
import {
  attachCourseWithoutSectionHistory,
  createRecentLearningDouble,
} from "./support/fake-recent-learning.mjs";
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
    fullPage: ![
      "courses-mobile",
      "network-mobile-node-detail",
      "navigation-mobile-network-link",
    ].includes(name),
    animations: "disabled",
  });
}

const graph = (page) => page.getByRole("img", { name: "课程和章节关系图" });
const inspector = (page) => page.getByRole("complementary", { name: "节点与详情" });
const scope = (courseId, sectionId) =>
  `/semantic-network?courseId=${courseId}${sectionId ? `&sectionId=${sectionId}` : ""}`;

const openList = (page) => page.getByRole("button", { name: "打开节点列表" }).click();
const nodeList = (page) => inspector(page).locator(".semantic-node-groups");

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
  await expect(page.getByRole("link", { name: "课程网络" })).toBeVisible();
  await capture(page, "navigation-desktop-network-link");
  await page.getByRole("link", { name: "课程网络" }).click();
  await expect(graph(page).locator("canvas").last()).toBeAttached();
  await expect(page.getByRole("heading", { name: "课程网络", level: 1 })).toBeVisible();
  await capture(page, "network-desktop-courses");
  await openList(page);
  const list = nodeList(page);
  const pick = list.getByRole("button", { name: "数据结构示例课" });
  await pick.focus();
  await pick.press("Enter");
  await expect(inspector(page).getByRole("heading", { name: "数据结构示例课" })).toBeVisible();
  await inspector(page).getByRole("button", { name: "展开章节" }).click();
  await inspector(page).getByRole("button", { name: "返回节点列表" }).click();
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
  await expect(inspector(page).getByRole("button", { name: /事务隔离/ })).toBeVisible();
  await inspector(page).getByRole("button", { name: "收起章节" }).click();
  await inspector(page).getByRole("button", { name: "返回节点列表" }).click();
  await expect(list.getByRole("button", { name: "事务隔离" })).toHaveCount(0);
  await concept.click();
  await page.getByText("图谱筛选").click();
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
  await expect(page.getByRole("heading", { name: "章节网络", level: 1 })).toBeVisible();
  await page.getByRole("button", { name: "适应画布" }).click();
  await capture(page, "network-desktop-chapters");
  await expect(page.getByRole("button", { name: /重置视图|全屏/ })).toHaveCount(0);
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
  await openList(page);
  const list = nodeList(page);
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
  await expect(page.getByRole("link", { name: "课程网络" })).toBeVisible();
  await capture(page, "navigation-mobile-network-link");
  await page.getByRole("link", { name: "课程网络" }).click();
  await expect(page).toHaveURL("/semantic-network");
  await page.goto(scope(READING_IDS.courseId));
  await expect(graph(page)).toBeVisible();
  await expect(page.getByText("图谱筛选")).toBeVisible();
  await capture(page, "network-mobile-chapters");
  await page.getByText("图谱筛选").click();
  await expect(page.getByLabel("关联强度")).toBeVisible();
  await capture(page, "network-mobile-filters");
  await page.getByText("图谱筛选").click();
  await openList(page);
  const list = nodeList(page);
  await list.getByRole("button", { name: "1.2 第一个概念" }).click();
  await expect(inspector(page).getByRole("heading", { name: "1.2 第一个概念" })).toBeVisible();
  await inspector(page).evaluate((panel) => panel.scrollTo(0, 0));
  await capture(page, "network-mobile-node-detail");
  await inspector(page).getByRole("button", { name: "返回节点列表" }).click();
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
  await expect(page.getByRole("heading", { name: "章节网络", level: 2 })).toBeVisible();
  await expect(graph(page).locator("canvas").last()).toBeAttached();
  expect(state.requests.at(-1).url.searchParams.get("includeCrossCourse")).toBe("false");
  await expect(inspector(page).getByRole("button", { name: "B 树与索引" })).toHaveCount(0);
  await capture(page, "reading-course-network-entry");
  await page.goto(`/courses/${courseId}/sections/${reading.concept}`);
  await expect(page.getByRole("link", { name: "章节网络" })).toHaveAttribute("href", requested);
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

test("course overview shows every computed pair at the server minimum and restores a stable layout", async ({
  page,
}) => {
  await setup(page);
  const snapshot = {
    nodes: [
      ...courses,
      ...Array.from({ length: 35 }, (_, i) => {
        const courseId = `ab42e431-8a6c-42ad-90c1-${String(i).padStart(12, "0")}`;
        return {
          ...courses[0],
          nodeKey: `COURSE:${courseId}`,
          courseId,
          title: "没有关联的计算机网络实验课程" + i,
        };
      }),
    ],
    edges: courses.slice(1).map((target, i) => ({
      edgeType: "COURSE_SIMILARITY",
      source: courses[0].nodeKey,
      target: target.nodeKey,
      similarity: 0.65 + i * 0.01,
    })),
  };
  const categories = new Map(
    snapshot.nodes.filter((n) => n.category).map((n) => [n.category.categoryId, n.category]),
  );
  await page.route("**/api/v1/public/course-categories", (route) =>
    route.fulfill({ json: { items: [...categories.values()] } }),
  );
  await page.route("**/api/v1/semantic-network?*", (route) =>
    route.fulfill({
      json: {
        ...snapshot,
        networkAvailability: "READY",
        projectionId: courses[0].contentId,
        minimumSimilarity: 0.65,
        computedAt: null,
        nextCursor: null,
      },
    }),
  );
  await page.setViewportSize({ width: 1440, height: 900 });
  await page.goto("/semantic-network");
  await expect(graph(page).locator("canvas").last()).toBeAttached();
  await expect(page.getByText(`43 门课程 · ${snapshot.edges.length} 条关联`)).toBeVisible();
  await expect(inspector(page)).toHaveCount(0);
  await capture(page, "courses-many");
  await checkResetLayout(page);
  await openList(page);
  await expect(nodeList(page).getByRole("button")).toHaveCount(43);
  await expect(inspector(page).getByText("关联课程数")).toBeVisible();
  await expect(
    inspector(page)
      .getByRole("button", { name: /关联课程 0 门/ })
      .first(),
  ).toBeVisible();
  const swatches = await page
    .getByRole("list", { name: "课程分类" })
    .locator("i")
    .evaluateAll((items) => items.map((item) => getComputedStyle(item).backgroundColor));
  expect(new Set(swatches).size).toBeGreaterThan(1);
  await capture(page, "courses-list");
  const listWidth = await inspector(page).evaluate((el) => el.clientWidth);
  await nodeList(page).getByRole("button").first().click();
  await expect(inspector(page).getByText("相似度")).toBeVisible();
  await expect(nodeList(page)).toHaveCount(0);
  expect(await inspector(page).evaluate((el) => el.clientWidth)).toBe(listWidth);
  await capture(page, "courses-detail");
  await inspector(page).getByRole("button", { name: "返回课程列表" }).click();
  await page.getByText("图谱筛选").click();
  await expect(page.getByRole("slider")).toHaveValue("0.65");
  await page.getByRole("slider").fill("1");
  await expect(page.getByText("43 门课程 · 0 条关联")).toBeVisible();
  await expect(inspector(page).getByRole("button", { name: /关联课程 0 门/ })).toHaveCount(43);
  await page.getByRole("slider").fill("0.65");
  await page.getByLabel(/显示未关联节点/).check();
  await capture(page, "courses-all");
  await page.getByLabel(/显示未关联节点/).uncheck();
  await page.getByText("图谱筛选").click();
  const last = inspector(page).getByRole("button").last();
  await last.scrollIntoViewIfNeeded();
  const scroll = await inspector(page).evaluate((el) => el.scrollTop);
  await last.click();
  await expect(inspector(page).getByText("当前筛选下没有关联。")).toBeVisible();
  await inspector(page).getByRole("button", { name: "返回课程列表" }).click();
  await expect(last).toBeFocused();
  expect(await inspector(page).evaluate((el) => el.scrollTop)).toBe(scroll);
  await inspector(page).getByRole("button", { name: "关闭面板" }).click();
  await page.setViewportSize({ width: 390, height: 844 });
  await capture(page, "courses-mobile");
});

test("course reading survives a graph failure and the embedded network can recover", async ({
  page,
}) => {
  const state = await setup(page);
  state.failGraph = 503;
  await page.goto(`/courses/${READING_IDS.courseId}`);
  const network = page.getByRole("region", { name: "章节网络" });
  await expect(network.getByRole("alert")).toBeVisible();
  await expect(page.getByRole("link", { name: "继续学习" })).toHaveAttribute(
    "href",
    `/courses/${READING_IDS.courseId}/sections/${READING_IDS.sections.concept}`,
  );
  await expect(page.locator(".reading-position")).toContainText("1.2 第一个概念");
  await expect(page.locator('.reading-toc [aria-current="location"]')).toHaveText("1.2 第一个概念");
  await expect(network.getByRole("link")).toHaveCount(0);
  state.failGraph = 0;
  await network.getByRole("button", { name: "重试知识网络" }).click();
  await expect(graph(page)).toBeVisible();
  await expect(network.getByRole("searchbox")).toHaveCount(0);
  await expect(network.getByText("图谱筛选")).toBeVisible();
  await expect(network.getByRole("list", { name: "课程分类" })).toHaveText("算法与数据结构");
  await page.setViewportSize({ width: 390, height: 844 });
  await capture(page, "reading-mobile-chapters");
  await openList(page);
  await nodeList(page).getByRole("button", { name: "1.2 第一个概念" }).click();
  await expect(network.getByRole("link", { name: "打开正文" })).toHaveAttribute(
    "href",
    `/courses/${READING_IDS.courseId}/sections/${READING_IDS.sections.concept}`,
  );
});

test("course home fits the graph, opens a node on demand and restores the full canvas", async ({
  page,
}) => {
  await setup(page);
  await page.goto(`/courses/${READING_IDS.courseId}`);
  const canvas = graph(page);
  await expect(canvas.locator("canvas").last()).toBeVisible();
  await expect(inspector(page)).toHaveCount(0);
  const height = (await page.locator(".semantic-stage").boundingBox()).height;
  expect(height).toBeGreaterThanOrEqual(420);
  expect(height).toBeLessThanOrEqual(480);
  const width = (await canvas.boundingBox()).width;
  expect(width).toBe((await page.locator(".reading-main").boundingBox()).width);
  await canvas.hover();
  await capture(page, "reading-hover");
  await canvas.click();
  await expect(inspector(page)).toBeVisible();
  await expect(inspector(page).getByRole("link", { name: "进入学习" })).toHaveAttribute(
    "href",
    `/courses/${READING_IDS.courseId}/sections/${READING_IDS.sections.concept}`,
  );
  await capture(page, "reading-detail");
  await page.keyboard.press("Escape");
  await expect(inspector(page)).toHaveCount(0);
  expect((await canvas.boundingBox()).width).toBe(width);
  for (const width of [320, 390, 768, 1024, 1440]) {
    await page.setViewportSize({ width, height: 844 });
    expect(await page.locator("body").evaluate((el) => el.scrollWidth)).toBeLessThanOrEqual(width);
  }
});
test("a stale resume position falls back to the first published section", async ({ page }) => {
  await setup(page);
  const { courseId, sections } = READING_IDS;
  await page.route("**/api/v1/me/recent-courses", (route) =>
    route.fulfill({
      json: { items: [{ courseId, resumeSection: { sectionId: "deleted", title: "已删除" } }] },
    }),
  );
  await page.goto(`/courses/${courseId}`);
  await expect(graph(page)).toBeVisible();
  await expect(page.getByRole("link", { name: "开始学习" })).toHaveAttribute(
    "href",
    `/courses/${courseId}/sections/${sections.start}`,
  );
  await expect(page.locator(".reading-position")).toHaveCount(0);
});

test.describe("touch chapter navigation", () => {
  test.use({ hasTouch: true, viewport: { width: 390, height: 844 } });
  test("tap a node, dismiss details and resume from the mobile outline", async ({ page }) => {
    await setup(page);
    await page.goto(`/courses/${READING_IDS.courseId}`);
    const canvas = graph(page);
    await expect(canvas.locator("canvas").last()).toBeVisible();
    await canvas.tap();
    await expect(inspector(page).getByRole("link", { name: "进入学习" })).toBeVisible();
    await inspector(page).getByRole("button", { name: "关闭面板" }).tap();
    await expect(inspector(page)).toHaveCount(0);
    await page.getByRole("button", { name: "放大" }).tap();
    await page.getByRole("button", { name: "适应画布" }).tap();
    await page.getByRole("button", { name: "打开导航" }).tap();
    const active = page.locator('.mobile-course-toc [aria-current="location"]');
    await expect(active).toBeInViewport();
    await active.tap();
    await expect(page.getByRole("heading", { level: 1, name: "1.2 第一个概念" })).toBeVisible();
    await capture(page, "reading-mobile-section");
  });
});

async function checkResetLayout(page) {
  const canvas = graph(page);
  const before = await canvas.screenshot();
  await page.getByRole("button", { name: "放大" }).click();
  await expect.poll(async () => before.equals(await canvas.screenshot())).toBe(false);
  await page.getByRole("button", { name: "重置布局" }).click();
  await page.mouse.move(0, 0);
  await expect.poll(async () => before.equals(await canvas.screenshot())).toBe(true);
}

for (const [chunk, label] of [
  ["SemanticNetworkPage", "章节网络"],
  ["NetworkCanvas", "网络画布"],
]) {
  test(`course reading survives a rejected ${chunk} chunk and retries locally`, async ({
    page,
  }) => {
    await setup(page);
    const { courseId, sections } = READING_IDS;
    await attachCourseWithoutSectionHistory(page);
    const match = new RegExp(`/[^/]*${chunk}_tsx[.]js(?:[?].*)?$`, "u");
    await page.route(match, (route) => route.abort("failed"));
    await page.goto(`/courses/${courseId}`);
    const retry = page.getByRole("button", { name: `重试加载${label}` });
    await expect(retry).toBeVisible();
    await expect(page.getByRole("heading", { name: "数据结构示例课", level: 1 })).toBeVisible();
    await expect(page.locator(".reading-toc-link:visible")).toHaveCount(4);
    await expect(page.getByRole("link", { name: "开始学习" })).toHaveAttribute(
      "href",
      `/courses/${courseId}/sections/${sections.start}`,
    );
    await capture(page, chunk === "NetworkCanvas" ? "canvas-failure" : "network-failure");
    await page.unroute(match);
    const reloads = [];
    page.on("request", (req) => {
      if (req.isNavigationRequest()) reloads.push(req.url());
    });
    await retry.click();
    await expect(graph(page).locator("canvas").last()).toBeVisible();
    expect(reloads).toEqual([]);
  });
}

test("a course outside the recent four waits for the visit and the fresh position", async ({
  page,
}) => {
  await setup(page);
  const { courseId, sections } = READING_IDS;
  const previous = courses.slice(1, 5).map((c) => ({
    courseId: c.courseId,
    title: c.title,
    visitedAt: "2026-12-21T12:00:00Z",
    visitedSectionIds: [],
  }));
  const visit = Promise.withResolvers();
  const read = Promise.withResolvers();
  let committed = false,
    reads = 0;
  await page.route("**/api/v1/learning/visits", async (route) => {
    await visit.promise;
    committed = true;
    await route.fulfill({ status: 204 });
  });
  await page.route("**/api/v1/me/recent-courses", async (route) => {
    reads++;
    const items = committed
      ? [{ courseId, resumeSection: { sectionId: sections.concept } }, ...previous.slice(0, 3)]
      : previous;
    if (committed) await read.promise;
    await route.fulfill({ json: { items } });
  });
  await page.goto("/dashboard");
  await expect(page.locator(".learning-course")).toHaveCount(4);
  await page.getByRole("link", { name: "课程网络", exact: true }).click();
  await openList(page);
  await nodeList(page)
    .getByRole("button", { name: /数据结构示例课/ })
    .click();
  const dashboardReads = reads;
  expect(dashboardReads).toBeGreaterThan(0);
  await inspector(page).getByRole("link", { name: "打开课程" }).click();
  await expect(page.getByText("正在确认学习位置…")).toBeVisible();
  await expect(graph(page)).toBeVisible();
  expect(reads).toBe(dashboardReads);
  await expect(page.getByRole("link", { name: /开始学习|继续学习/ })).toHaveCount(0);
  visit.resolve();
  await expect.poll(() => reads).toBe(dashboardReads + 1);
  await expect(page.getByText("正在确认学习位置…")).toBeVisible();
  await expect(page.getByRole("link", { name: /开始学习|继续学习/ })).toHaveCount(0);
  await capture(page, "position-loading");
  read.resolve();
  await expect(page.getByRole("link", { name: "继续学习" })).toHaveAttribute(
    "href",
    `/courses/${courseId}/sections/${sections.concept}`,
  );
  await expect(page.locator(".reading-toc .is-current")).toHaveText("1.2 第一个概念");
});

test("failed or missing course position never implies a first visit", async ({ page }) => {
  await setup(page);
  const { courseId, sections } = READING_IDS;
  let attempts = 0;
  await page.route("**/api/v1/me/recent-courses", (route) => {
    attempts++;
    if (attempts === 1)
      return route.fulfill({ status: 503, json: { code: "STATISTICS_UNAVAILABLE" } });
    return route.fulfill({
      json: {
        items:
          attempts === 2 ? [] : [{ courseId, resumeSection: { sectionId: sections.advanced } }],
      },
    });
  });
  await page.goto(`/courses/${courseId}`);
  const retry = page.getByRole("button", { name: "重试读取", exact: true });
  await expect(retry).toBeVisible();
  await expect(graph(page)).toBeVisible();
  await capture(page, "position-failure");
  for (const attempt of [1, 2]) {
    await expect.poll(() => attempts).toBe(attempt);
    await expect(retry).toBeVisible();
    await expect(page.getByRole("link", { name: /开始学习|继续学习/ })).toHaveCount(0);
    await expect(page.locator(".reading-toc-link:visible")).toHaveCount(4);
    await retry.click();
  }
  await expect(page.getByRole("link", { name: "继续学习" })).toHaveAttribute(
    "href",
    `/courses/${courseId}/sections/${sections.advanced}`,
  );
});

test("a canvas initialization exception leaves reading and the accessible list available", async ({
  page,
}) => {
  await setup(page);
  await page.addInitScript(() => {
    const original = HTMLCanvasElement.prototype.getContext;
    HTMLCanvasElement.prototype.getContext = function (...args) {
      if (document.querySelector(".semantic-canvas"))
        throw new Error("Canvas initialization failed");
      return original.apply(this, args);
    };
  });
  await page.goto(`/courses/${READING_IDS.courseId}`);
  await expect(page.getByRole("button", { name: "重试加载网络画布" })).toBeVisible();
  await expect(page.getByRole("link", { name: "继续学习" })).toBeVisible();
  await openList(page);
  await nodeList(page).getByRole("button", { name: "1.2 第一个概念" }).click();
  await inspector(page).getByRole("link", { name: "打开正文" }).click();
  await expect(page.getByRole("heading", { name: "1.2 第一个概念", level: 1 })).toBeVisible();
});

test("failed visit keeps the outline usable until the same visit is confirmed", async ({
  page,
}) => {
  await setup(page);
  let reads = 0;
  const ids = [];
  await page.route("**/api/v1/learning/visits", (route) => {
    ids.push(route.request().postDataJSON().visitId);
    return ids.length === 1
      ? route.fulfill({ status: 503, json: { code: "STATISTICS_UNAVAILABLE" } })
      : route.fallback();
  });
  await page.route("**/api/v1/me/recent-courses", (route) => {
    reads++;
    return route.fallback();
  });
  await page.goto(`/courses/${READING_IDS.courseId}`);
  const retry = page.getByRole("alert").getByRole("button", { name: "重试", exact: true });
  await expect(retry).toBeVisible();
  await expect(page.locator(".reading-toc-link:visible")).toHaveCount(4);
  await expect(page.getByRole("link", { name: /开始学习|继续学习/ })).toHaveCount(0);
  expect(reads).toBe(0);
  await retry.click();
  await expect(page.getByRole("link", { name: "继续学习" })).toBeVisible();
  expect(ids).toEqual([ids[0], ids[0]]);
  expect(reads).toBe(1);
});
