import { expect, test } from "@playwright/test";
import { mockAdminApi } from "./support/admin-api.mjs";

const OVERVIEW = "/statistics";

async function open(page, path) {
  const server = await mockAdminApi(page);
  server.signInAs("ADMIN");
  await page.goto(path);
  return server;
}

test.describe("统计概览", () => {
  test("侧栏与首张卡片对齐，滚动后吸顶", async ({ page }) => {
    await page.setViewportSize({ width: 1280, height: 600 });
    await open(page, OVERVIEW);
    const nav = page.locator(".statistics-subnav");
    const card = page.locator(".statistics-card").first();
    await expect(card).toBeVisible();
    expect((await nav.boundingBox()).y).toBeCloseTo((await card.boundingBox()).y, 0);
    await page.evaluate(() => window.scrollTo(0, 350));
    await expect.poll(async () => (await nav.boundingBox()).y).toBeCloseTo(84, 0);
    expect((await card.boundingBox()).y).toBeLessThan(0);
  });

  test("四张卡片独立读取并显示各自口径", async ({ page }) => {
    await open(page, OVERVIEW);

    await expect(page.getByRole("heading", { name: "统计概览", level: 2 })).toBeVisible();
    const cards = page.locator(".statistics-card");
    await expect(cards).toHaveCount(4);
    await expect(page.getByRole("article", { name: "活跃学生" })).toContainText("213");
    await expect(page.getByRole("article", { name: "待处理纠错" })).toContainText("5");
    await expect(page.getByRole("article", { name: "模型调用 / 失败" })).toContainText("失败");
    await expect(page.getByText("* 表示当天仅统计部分时段。")).toBeVisible();
    await expect(page.getByRole("heading", { name: "学习趋势" })).toBeVisible();
    await expect(page.locator("figure.daily-chart")).toHaveCount(1);
    await expect(page.locator("figure.daily-chart")).toHaveAttribute("data-bucket-count", "7");
  });

  test("一张卡片依赖故障只影响该卡片", async ({ page }) => {
    const server = await mockAdminApi(page);
    server.signInAs("ADMIN");
    await page.route("**/api/v1/admin/statistics/feedback**", (route) =>
      route.fulfill({
        status: 503,
        contentType: "application/json",
        body: JSON.stringify({
          code: "STATISTICS_UNAVAILABLE",
          message: "统计暂不可用，请稍后重试。",
        }),
      }),
    );
    await page.goto(OVERVIEW);

    await expect(page.getByRole("article", { name: "活跃学生" })).toContainText("213");
    const failed = page.getByRole("article", { name: "待处理纠错" });
    await expect(failed).toContainText("暂不可用");
    await expect(failed.getByRole("button", { name: "重试" })).toBeVisible();
    await expect(page.locator("figure.daily-chart")).toHaveCount(1);
  });
});

test.describe("统计概览周期与子页", () => {
  test("切换 7/30 天时选中态与数据一起更新", async ({ page }) => {
    const server = await open(page, OVERVIEW);
    const seven = page.getByRole("button", { name: "近 7 天" });
    const thirty = page.getByRole("button", { name: "近 30 天" });
    await expect(seven).toHaveAttribute("aria-pressed", "true");
    await expect(thirty).toHaveAttribute("aria-pressed", "false");
    const selectedColor = await seven.evaluate(
      (element) => getComputedStyle(element).backgroundColor,
    );
    const idleColor = await thirty.evaluate((element) => getComputedStyle(element).backgroundColor);
    expect(selectedColor).not.toBe(idleColor);
    await expect(page.getByRole("article", { name: "活跃学生" })).toContainText("213");

    await thirty.click();
    await expect(thirty).toHaveAttribute("aria-pressed", "true");
    await expect(thirty).toHaveClass(/is-selected/u);
    await expect(seven).toHaveAttribute("aria-pressed", "false");
    await expect(page.getByRole("article", { name: "活跃学生" })).toContainText("512");
    await expect(page.getByRole("article", { name: "活跃学生" })).not.toContainText("213");
    await expect(page.locator("figure.daily-chart")).toHaveAttribute("data-bucket-count", "30");
    await expect
      .poll(() => server.state.statisticsRequests.some((row) => row.period === "30d"))
      .toBe(true);
  });
});

test.describe("学习统计", () => {
  test("人数与访问次数分开显示，并按日成图", async ({ page }) => {
    await open(page, "/statistics/learning");

    await expect(page.getByRole("heading", { name: "学习统计", level: 2 })).toBeVisible();
    await expect(page.getByText("1,204")).toBeVisible();
    await expect(page.getByText("所选周期内，同一名学生只计一次。")).toBeVisible();
    await expect(page.getByText("3,876")).toBeVisible();
    await expect(page.getByText("2,540")).toBeVisible();
    await expect(page.locator("figure.daily-chart")).toHaveCount(3);
    const questions = page.getByRole("region", { name: "学生新增提问" });
    await expect(questions.locator(".statistics-figure")).toHaveText("21");
    await expect(questions.locator("figure.daily-chart")).toHaveAttribute("data-bucket-count", "7");
    await expect(page.getByRole("region", { name: "统计窗口" })).toBeVisible();
  });
});

test.describe("纠错统计", () => {
  test("阶段分布、指标与处理入口", async ({ page }) => {
    await open(page, "/statistics/feedback");

    await expect(page.getByRole("heading", { name: "纠错统计", level: 2 })).toBeVisible();
    await expect(page.locator(".stage-bar")).toHaveCount(3);
    await expect(page.getByText("1.5 小时")).toBeVisible();
    await expect(
      page.locator(".statistics-content").getByRole("link", { name: "反馈处理" }),
    ).toBeVisible();
    await expect(page.locator("figure.daily-chart")).toHaveCount(1);
    await expect(page.locator("figure.daily-chart figcaption")).toContainText("北京时间");
  });
});

test.describe("对象统计选择", () => {
  test("按真实课程名称选择并清除对象，不需要手填 UUID", async ({ page }) => {
    const server = await open(page, `${OVERVIEW}/objects`);

    await expect(page.getByLabel("对象 ID")).toHaveCount(0);
    await expect(page.locator("input")).toHaveCount(0);
    const courseSelect = page.getByLabel("课程", { exact: true });
    await courseSelect.selectOption({ label: "数据结构示例课" });

    await expect(page.getByRole("heading", { name: "课程：数据结构示例课" })).toBeVisible();
    await expect(page.getByText("128", { exact: true })).toBeVisible();
    await expect
      .poll(() => server.state.statisticsRequests.at(-1))
      .toEqual({
        period: "7d",
        objectType: "course",
        objectId: server.statisticsObjectIds.course,
      });
    await expect(page).toHaveURL(
      new RegExp(`objectType=course&objectId=${server.statisticsObjectIds.course}`, "u"),
    );

    await page.getByRole("button", { name: "清除" }).click();
    await expect(page.getByText("请选择课程、节或资料", { exact: false })).toBeVisible();
    await expect(page.locator("figure.daily-chart")).toHaveCount(0);
  });
});

for (const path of ["/statistics", "/statistics/learning", "/statistics/feedback"]) {
  test(path + " 切换滚动 24 小时，缺失小时补零", async ({ page }) => {
    const server = await open(page, path);
    await page.getByRole("button", { name: "近 24 小时" }).click();
    const chart = page.locator("figure.daily-chart").first();
    await expect(chart).toHaveAttribute("data-hourly", "true");
    const buckets = chart.locator(".daily-chart-bucket");
    await expect(buckets).toHaveCount(24);
    await expect(buckets.nth(1).locator(".daily-chart-bar").first()).toHaveAttribute(
      "data-value",
      "0",
    );
    await expect(buckets.nth(2)).toHaveAttribute("title", /北京时间.*02:00 至 .*03:00/u);
    expect(server.state.statisticsRequests.some((item) => item.period === "24h")).toBe(true);
    if (path === "/statistics/learning")
      await expect(page.locator('figure[data-hourly="true"]')).toHaveCount(3);
    await page.getByRole("button", { name: "近 7 天" }).click();
    await expect(chart).toHaveAttribute("data-bucket-count", "7");
  });
}

for (const kind of ["course", "section", "material"]) {
  test("对象统计 " + kind + " 的全天范围保留累计人数", async ({ page }) => {
    const server = await mockAdminApi(page);
    server.signInAs("ADMIN");
    const ids = server.statisticsObjectIds;
    await page.goto(
      `/statistics/objects?objectType=${kind}&objectId=${ids[kind]}&courseId=${ids.course}`,
    );
    const total = page
      .locator(".summary-grid div")
      .filter({ hasText: "累计去重学生" })
      .locator("dd")
      .first();
    const before = await total.innerText();
    await page.getByRole("button", { name: "近 24 小时" }).click();
    await expect(page.locator("figure.daily-chart")).toHaveAttribute("data-bucket-count", "24");
    await expect(total).toHaveText(before);
    expect(server.state.statisticsRequests.at(-1)).toMatchObject({
      period: "24h",
      objectType: kind,
    });
  });
}
test("模型用量 24 小时的调用明细和汇总趋势共用完整起止时刻", async ({ page }) => {
  const requests = [];
  page.on("request", (req) => {
    const u = new URL(req.url());
    if (u.pathname.includes("/admin/llm-calls")) requests.push(u);
  });
  await open(page, "/statistics/model-usage");
  await page.getByRole("button", { name: "近 7 天" }).click();
  await expect(page.getByRole("heading", { name: "按日趋势" })).toBeVisible();
  requests.length = 0;
  await page.getByRole("button", { name: "近 24 小时" }).click();
  await expect(page.locator("figure.daily-chart")).toHaveAttribute("data-bucket-count", "24");
  await expect
    .poll(() => requests.filter((u) => u.pathname.endsWith("/llm-calls")).length)
    .toBeGreaterThan(0);
  const hourly = requests.filter(
    (u) =>
      Date.parse(u.searchParams.get("to")) - Date.parse(u.searchParams.get("from")) === 86400000,
  );
  expect(hourly.some((u) => u.searchParams.get("includeDaily") === "true")).toBe(true);
  expect(hourly.some((u) => u.pathname.endsWith("/llm-calls"))).toBe(true);
  expect(new Set(hourly.map((u) => u.searchParams.get("from"))).size).toBe(1);
});
