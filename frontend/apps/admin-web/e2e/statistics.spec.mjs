import { expect, test } from "@playwright/test";
import { mockAdminApi } from "./support/admin-api.mjs";

const OVERVIEW = "/statistics";

async function chartSeriesValues(page, series) {
  return page
    .locator(`figure.daily-chart [data-series="${series}"]`)
    .evaluateAll((bars) => bars.map((bar) => bar.dataset.value));
}

async function open(page, path) {
  const server = await mockAdminApi(page);
  server.signInAs("ADMIN");
  await page.goto(path);
  return server;
}

test.describe("统计概览", () => {
  test("四张卡片独立读取并显示各自口径", async ({ page }) => {
    await open(page, OVERVIEW);

    await expect(page.getByRole("heading", { name: "统计概览", level: 2 })).toBeVisible();
    const cards = page.locator(".statistics-card");
    await expect(cards).toHaveCount(4);
    await expect(page.getByRole("article", { name: "活跃学生" })).toContainText("213");
    await expect(page.getByRole("article", { name: "待处理纠错" })).toContainText("5");
    await expect(page.getByRole("article", { name: "模型调用 / 失败" })).toContainText("失败");
    await expect(page.getByText(/分桶按北京时间（Asia\/Shanghai）自然日切分/)).toBeVisible();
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

test.describe("统计概览趋势", () => {
  test("按北京时间补齐缺失日并保留首尾部分日", async ({ page }) => {
    const server = await mockAdminApi(page);
    server.signInAs("ADMIN");
    const daily = [
      {
        bucketFrom: "2026-12-01T00:00:00Z",
        bucketTo: "2026-12-01T16:00:00Z",
        activeStudents: 1,
        courseVisits: 2,
        sectionVisits: 3,
        materialVisits: 4,
      },
      {
        bucketFrom: "2026-12-02T16:00:00Z",
        bucketTo: "2026-12-03T16:00:00Z",
        activeStudents: 1,
        courseVisits: 5,
        sectionVisits: 6,
        materialVisits: 7,
      },
    ];
    await page.route(/\/api\/v1\/admin\/statistics\?/u, (route) =>
      route.fulfill({
        status: 200,
        contentType: "application/json",
        body: JSON.stringify({
          activeStudents: 99,
          courseVisits: 1000,
          sectionVisits: 2000,
          materialVisits: 3000,
          from: "2026-12-01T00:00:00Z",
          to: "2026-12-04T00:00:00Z",
          asOf: "2026-12-04T00:00:00Z",
          daily,
        }),
      }),
    );
    await page.goto(OVERVIEW);

    const chart = page.locator("figure.daily-chart");
    await expect(chart).toHaveAttribute("data-bucket-count", "4");
    expect(await chartSeriesValues(page, "courseVisits")).toEqual(["2", "0", "5", "0"]);
    expect(await chartSeriesValues(page, "sectionVisits")).toEqual(["3", "0", "6", "0"]);
    expect(await chartSeriesValues(page, "materialVisits")).toEqual(["4", "0", "7", "0"]);
    await expect(chart.locator(".daily-chart-tick")).toHaveText([
      "12-01*",
      "12-02",
      "12-03",
      "12-04*",
    ]);
    const starts = await chart
      .locator(".daily-chart-bucket")
      .evaluateAll((buckets) => buckets.map((bucket) => bucket.dataset.bucketFrom));
    expect(starts).toEqual([
      "2026-12-01T00:00:00Z",
      "2026-12-01T16:00:00Z",
      "2026-12-02T16:00:00Z",
      "2026-12-03T16:00:00Z",
    ]);
  });
});

test.describe("统计概览空响应与失败", () => {
  test("成功空响应补为全零，图表失败不补为全零", async ({ page }) => {
    const server = await mockAdminApi(page);
    server.signInAs("ADMIN");
    await page.route(/\/api\/v1\/admin\/statistics\?/u, (route) =>
      route.fulfill({
        status: 200,
        contentType: "application/json",
        body: JSON.stringify({
          activeStudents: 0,
          courseVisits: 0,
          sectionVisits: 0,
          materialVisits: 0,
          from: "2026-11-30T16:00:00Z",
          to: "2026-12-07T16:00:00Z",
          asOf: "2026-12-07T16:00:00Z",
          daily: [],
        }),
      }),
    );
    await page.goto(OVERVIEW);
    const chart = page.locator("figure.daily-chart");
    await expect(chart).toHaveAttribute("data-bucket-count", "7");
    expect(await chartSeriesValues(page, "courseVisits")).toEqual([
      "0",
      "0",
      "0",
      "0",
      "0",
      "0",
      "0",
    ]);
    await expect(chart.locator(".daily-chart-tick.is-partial")).toHaveCount(0);

    await page.unroute(/\/api\/v1\/admin\/statistics\?/u);
    await page.route(/\/api\/v1\/admin\/statistics\?/u, (route) =>
      route.fulfill({
        status: 503,
        contentType: "application/json",
        body: JSON.stringify({
          code: "STATISTICS_UNAVAILABLE",
          message: "统计暂不可用，请稍后重试。",
        }),
      }),
    );
    await page.reload();
    const trend = page
      .locator(".statistics-panel")
      .filter({ has: page.getByRole("heading", { name: "学习趋势" }) });
    await expect(trend).toContainText("暂不可用");
    await expect(trend.locator("figure.daily-chart")).toHaveCount(0);
  });
});

test.describe("统计概览周期与子页", () => {
  test("学习统计故障不连带其他概览卡片", async ({ page }) => {
    const server = await mockAdminApi(page);
    server.signInAs("ADMIN");
    await page.route(/\/api\/v1\/admin\/statistics\?/u, (route) =>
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

    await expect(page.getByRole("article", { name: "待处理纠错" })).toContainText("5");
    await expect(page.getByRole("article", { name: "模型调用 / 失败" })).toContainText("失败");
    const trend = page
      .locator(".statistics-panel")
      .filter({ has: page.getByRole("heading", { name: "学习趋势" }) });
    await expect(trend).toContainText("暂不可用");
    await expect(trend.getByRole("button", { name: "重试" })).toBeVisible();
    await expect(trend.locator("figure.daily-chart")).toHaveCount(0);
  });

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

  test("子菜单直达并高亮当前页", async ({ page }) => {
    await open(page, "/statistics/learning");

    const subnav = page.getByRole("navigation", { name: "统计子页" });
    await expect(subnav.getByRole("link", { name: /学习/ })).toHaveAttribute(
      "aria-current",
      "page",
    );
    await expect(page.getByRole("heading", { name: "学习统计", level: 2 })).toBeVisible();
  });
});

test.describe("学习统计", () => {
  test("人数与访问次数分开显示，并按日成图", async ({ page }) => {
    await open(page, "/statistics/learning");

    await expect(page.getByRole("heading", { name: "学习统计", level: 2 })).toBeVisible();
    await expect(page.getByText("1,204")).toBeVisible();
    await expect(page.getByText("3,876")).toBeVisible();
    await expect(page.getByText("2,540")).toBeVisible();
    await expect(page.locator("figure.daily-chart")).toHaveCount(2);
    await expect(page.getByRole("region", { name: "统计窗口" })).toBeVisible();
  });

  test("切换 30 天后重新请求同一接口", async ({ page }) => {
    const server = await open(page, "/statistics/learning");
    const thirty = page.getByRole("button", { name: "近 30 天" });
    await thirty.click();

    await expect
      .poll(() => server.state.statisticsRequests.some((row) => row.period === "30d"))
      .toBe(true);
    await expect(thirty).toHaveAttribute("aria-pressed", "true");
    await expect(thirty).toHaveClass(/is-selected/u);
    await expect(page.getByText("512", { exact: true })).toBeVisible();
    await expect(page.locator("figure.daily-chart").first()).toHaveAttribute(
      "data-bucket-count",
      "30",
    );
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

  test("纠错趋势缺失日在前端补 0", async ({ page }) => {
    const server = await mockAdminApi(page);
    server.signInAs("ADMIN");
    await page.route(/\/api\/v1\/admin\/statistics\/feedback\?/u, (route) =>
      route.fulfill({
        status: 200,
        contentType: "application/json",
        body: JSON.stringify({
          total: 2,
          pending: 0,
          inProgress: 0,
          replied: 2,
          avgReplySeconds: 60,
          disputeCount: 0,
          fallbackCount: 0,
          from: "2026-12-01T00:00:00Z",
          to: "2026-12-03T00:00:00Z",
          asOf: "2026-12-03T00:00:00Z",
          daily: [
            {
              bucketFrom: "2026-12-01T16:00:00Z",
              bucketTo: "2026-12-02T16:00:00Z",
              submitted: 2,
              replied: 1,
            },
          ],
        }),
      }),
    );
    await page.goto(`${OVERVIEW}/feedback`);
    const chart = page.locator("figure.daily-chart");
    await expect(chart).toHaveAttribute("data-bucket-count", "3");
    expect(await chartSeriesValues(page, "submitted")).toEqual(["0", "2", "0"]);
    expect(await chartSeriesValues(page, "replied")).toEqual(["0", "1", "0"]);
  });
});

test.describe("对象统计", () => {
  test("深链带入对象并显示累计人数与日趋势", async ({ page }) => {
    const server = await mockAdminApi(page);
    server.signInAs("ADMIN");
    const courseId = server.statisticsObjectIds.course;
    await page.goto(`${OVERVIEW}/objects?objectType=course&objectId=${courseId}`);

    await expect(page.getByRole("heading", { name: "对象统计", level: 2 })).toBeVisible();
    await expect(page.getByRole("heading", { name: "课程：数据结构示例课" })).toBeVisible();
    await expect(page.getByLabel("课程", { exact: true })).toHaveValue(courseId);
    await expect(page.getByText("128", { exact: true })).toBeVisible();
    await expect(page.getByText("640", { exact: true })).toBeVisible();
    await expect(page.locator("figure.daily-chart")).toHaveCount(1);
    expect(
      server.state.statisticsRequests.some(
        (row) => row.objectType === "course" && row.objectId === courseId,
      ),
    ).toBe(true);
  });

  test("对象不可见时提示", async ({ page }) => {
    const server = await mockAdminApi(page);
    server.signInAs("ADMIN");
    await page.goto(
      `${OVERVIEW}/objects?objectType=course&objectId=${server.statisticsObjectIds.missing}`,
    );

    await expect(page.getByRole("alert")).toContainText("对象不存在");
  });

  test("节详情链接自动选中课程与节", async ({ page }) => {
    const server = await mockAdminApi(page);
    server.signInAs("ADMIN");
    const { course: courseId, section: sectionId } = server.statisticsObjectIds;
    await page.goto(
      `${OVERVIEW}/objects?objectType=section&objectId=${sectionId}&courseId=${courseId}`,
    );

    await expect(page.getByLabel("对象类型")).toHaveValue("section");
    await expect(page.getByLabel("课程", { exact: true })).toHaveValue(courseId);
    await expect(page.getByLabel("节", { exact: true })).toHaveValue(sectionId);
    await expect(page.getByRole("heading", { name: "节：1.2 第一个概念" })).toBeVisible();
    await expect(page.getByText("64", { exact: true })).toBeVisible();
    expect(
      server.state.statisticsRequests.some(
        (row) => row.objectType === "section" && row.objectId === sectionId,
      ),
    ).toBe(true);
  });

  test("未携带课程参数的节深链仍解析真实名称", async ({ page }) => {
    const server = await mockAdminApi(page);
    server.signInAs("ADMIN");
    const { course: courseId, section: sectionId } = server.statisticsObjectIds;
    await page.goto(`${OVERVIEW}/objects?objectType=section&objectId=${sectionId}`);

    await expect(page.getByLabel("对象类型")).toHaveValue("section");
    await expect(page.getByLabel("课程", { exact: true })).toHaveValue(courseId);
    await expect(page.getByLabel("节", { exact: true })).toHaveValue(sectionId);
    await expect(page.getByRole("heading", { name: "节：1.2 第一个概念" })).toBeVisible();
    await expect(page.getByText("64", { exact: true })).toBeVisible();
    expect(
      server.state.statisticsRequests.some(
        (row) => row.objectType === "section" && row.objectId === sectionId,
      ),
    ).toBe(true);
  });

  test("对象趋势缺失日在前端补 0", async ({ page }) => {
    const server = await mockAdminApi(page);
    server.signInAs("ADMIN");
    const { course: courseId } = server.statisticsObjectIds;
    await page.route(/\/api\/v1\/admin\/statistics\/objects\?/u, (route) =>
      route.fulfill({
        status: 200,
        contentType: "application/json",
        body: JSON.stringify({
          objectType: "course",
          objectId: courseId,
          studentsTotal: 4,
          visitsInPeriod: 7,
          from: "2026-12-01T00:00:00Z",
          to: "2026-12-03T00:00:00Z",
          asOf: "2026-12-03T00:00:00Z",
          daily: [
            {
              bucketFrom: "2026-12-01T16:00:00Z",
              bucketTo: "2026-12-02T16:00:00Z",
              visits: 7,
            },
          ],
        }),
      }),
    );
    await page.goto(`${OVERVIEW}/objects?objectType=course&objectId=${courseId}`);
    const chart = page.locator("figure.daily-chart");
    await expect(chart).toHaveAttribute("data-bucket-count", "3");
    expect(await chartSeriesValues(page, "visits")).toEqual(["0", "7", "0"]);
  });

  test("非法对象链接不会发起统计查询", async ({ page }) => {
    const server = await open(page, `${OVERVIEW}/objects?objectType=course&objectId=not-a-uuid`);

    await expect(page.getByText("请选择课程、节或资料", { exact: false })).toBeVisible();
    expect(server.state.statisticsRequests.some((row) => row.objectType !== null)).toBe(false);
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

  test("按真实课程详情选择节与资料名称", async ({ page }) => {
    const server = await open(page, `${OVERVIEW}/objects`);
    await page.getByLabel("对象类型").selectOption("section");

    const courseSelect = page.getByLabel("课程", { exact: true });
    await courseSelect.selectOption({ label: "数据结构示例课" });
    const sectionSelect = page.getByLabel("节", { exact: true });
    await expect(sectionSelect).toBeEnabled();
    await sectionSelect.selectOption({ label: "1.2 第一个概念" });
    await expect(page.getByRole("heading", { name: "节：1.2 第一个概念" })).toBeVisible();
    await expect(page.getByText("64", { exact: true })).toBeVisible();
    await expect
      .poll(() => server.state.statisticsRequests.at(-1))
      .toEqual({
        period: "7d",
        objectType: "section",
        objectId: server.statisticsObjectIds.section,
      });

    await page.getByLabel("对象类型").selectOption("material");
    const materialSelect = page.getByLabel("资料", { exact: true });
    await expect(materialSelect).toBeEnabled();
    await materialSelect.selectOption({ label: "示例讲义.pdf" });
    await expect(page.getByRole("heading", { name: "资料：示例讲义.pdf" })).toBeVisible();
    await expect(page.getByText("96", { exact: true })).toBeVisible();
    await expect
      .poll(() => server.state.statisticsRequests.at(-1))
      .toEqual({
        period: "7d",
        objectType: "material",
        objectId: server.statisticsObjectIds.material,
      });
  });
});

test.describe("统计布局与响应式", () => {
  test("桌面窄左导航与右侧卡片，SVG 与卡片不溢出", async ({ page }) => {
    await page.setViewportSize({ width: 1280, height: 800 });
    await open(page, OVERVIEW);

    await expect(page.locator(".statistics-sidebar")).toBeVisible();
    await expect(page.locator(".statistics-subnav-select")).toBeHidden();
    await expect(page.locator("figure.daily-chart")).toBeVisible();
    const layout = await page.evaluate(() => {
      const sidebar = document.querySelector(".statistics-sidebar")?.getBoundingClientRect();
      const content = document.querySelector(".statistics-content")?.getBoundingClientRect();
      const overflowing = [
        ...document.querySelectorAll(
          ".statistics-card, .statistics-panel, figure.daily-chart, .daily-chart-plot",
        ),
      ]
        .filter((element) => element.scrollWidth > element.clientWidth + 1)
        .map((element) => `${element.className}:${element.scrollWidth}>${element.clientWidth}`);
      const svgs = [...document.querySelectorAll(".statistics-content svg")].map((element) => {
        const box = element.getBoundingClientRect();
        return { width: box.width, height: box.height };
      });
      return {
        sidebarWidth: sidebar?.width ?? 0,
        sidebarRight: sidebar?.right ?? 0,
        contentWidth: content?.width ?? 0,
        contentLeft: content?.left ?? 0,
        documentOverflow:
          document.documentElement.scrollWidth - document.documentElement.clientWidth,
        overflowing,
        svgs,
      };
    });
    expect(layout.sidebarWidth).toBeGreaterThan(0);
    expect(layout.sidebarWidth).toBeLessThan(layout.contentWidth);
    expect(layout.contentLeft).toBeGreaterThanOrEqual(layout.sidebarRight);
    expect(layout.documentOverflow).toBeLessThanOrEqual(1);
    expect(layout.overflowing).toEqual([]);
    expect(layout.svgs.length).toBeGreaterThan(0);
    for (const svg of layout.svgs) {
      expect(svg.width).toBeGreaterThan(0);
      expect(svg.width).toBeLessThanOrEqual(32);
      expect(svg.height).toBeLessThanOrEqual(32);
    }
  });

  test.describe("窄屏", () => {
    test.use({ viewport: { width: 390, height: 844 }, isMobile: true });

    test("只保留子页选择，概览与子页图表均不横向溢出", async ({ page }) => {
      await open(page, OVERVIEW);
      await expect(page.locator(".statistics-sidebar")).toBeHidden();
      await expect(page.locator(".statistics-subnav-select")).toBeVisible();
      await expect(page.getByRole("navigation", { name: "统计子页" })).toBeHidden();
      const subnavSelect = page.getByRole("combobox", { name: "统计子页" });
      await expect(subnavSelect).toBeVisible();
      await expect(subnavSelect).toHaveValue("/statistics");

      const checkLayout = async () =>
        page.evaluate(() => ({
          documentOverflow:
            document.documentElement.scrollWidth - document.documentElement.clientWidth,
          overflowing: [
            ...document.querySelectorAll(
              ".statistics-card, .statistics-cards, .statistics-panel, figure.daily-chart, .daily-chart-plot",
            ),
          ]
            .filter((element) => element.scrollWidth > element.clientWidth + 1)
            .map((element) => `${element.className}:${element.scrollWidth}>${element.clientWidth}`),
        }));

      const overviewLayout = await checkLayout();
      expect(overviewLayout.documentOverflow).toBeLessThanOrEqual(1);
      expect(overviewLayout.overflowing).toEqual([]);

      await page.getByRole("button", { name: "近 30 天" }).click();
      await expect(page.locator("figure.daily-chart")).toHaveAttribute("data-bucket-count", "30");
      await expect(page.getByRole("button", { name: "近 30 天" })).toHaveAttribute(
        "aria-pressed",
        "true",
      );
      const overviewThirty = await checkLayout();
      expect(overviewThirty.documentOverflow).toBeLessThanOrEqual(1);
      expect(overviewThirty.overflowing).toEqual([]);

      await subnavSelect.selectOption("/statistics/learning");
      await expect(page.getByRole("heading", { name: "学习统计", level: 2 })).toBeVisible();
      await expect(subnavSelect).toHaveValue("/statistics/learning");
      await expect(page.locator(".statistics-sidebar")).toBeHidden();
      await expect(page.locator("figure.daily-chart")).toHaveCount(2);
      const learningLayout = await checkLayout();
      expect(learningLayout.documentOverflow).toBeLessThanOrEqual(1);
      expect(learningLayout.overflowing).toEqual([]);

      await page.getByRole("button", { name: "近 30 天" }).click();
      await expect(page.locator("figure.daily-chart").first()).toHaveAttribute(
        "data-bucket-count",
        "30",
      );
      const learningThirty = await checkLayout();
      expect(learningThirty.documentOverflow).toBeLessThanOrEqual(1);
      expect(learningThirty.overflowing).toEqual([]);
    });
  });
});

test.describe("统计权限", () => {
  test("非管理员进入拒权页", async ({ page }) => {
    const server = await mockAdminApi(page);
    server.signInAs("STUDENT");
    await page.goto(OVERVIEW);

    await expect(page.getByRole("heading", { name: "当前账号无法进入管理端" })).toBeVisible();
  });
});

test("课程与资料目录按页加载全部真实名称", async ({ page }) => {
  const server = await mockAdminApi(page);
  server.signInAs("ADMIN");
  const firstCourse = "c2000000-0000-4000-8000-000000000001";
  const secondCourse = "c2000000-0000-4000-8000-000000000002";
  const firstMaterial = "c2000000-0000-4000-8000-000000000011";
  const secondMaterial = "c2000000-0000-4000-8000-000000000012";
  const courseRequests = [];
  const materialRequests = [];
  const courseItem = (courseId, name) => ({
    courseId,
    name,
    intro: "分页课程",
    category: null,
    tagIds: [],
    cover: null,
  });
  const materialItem = (materialId, name) => {
    const versionId = materialId.replace("0000-4000", "1000-4000");
    return {
      materialId,
      name,
      versionId,
      versionStatus: "AVAILABLE",
      activeVersionId: versionId,
      updatedAt: new Date().toISOString(),
    };
  };

  await page.route(/\/api\/v1\/courses(?:\?.*)?$/u, async (route) => {
    const url = new URL(route.request().url());
    const pageNumber = Number(url.searchParams.get("page"));
    courseRequests.push({ page: pageNumber, size: url.searchParams.get("size") });
    await route.fulfill({
      status: 200,
      contentType: "application/json",
      body: JSON.stringify({
        items:
          pageNumber === 1
            ? [courseItem(firstCourse, "第一页课程")]
            : pageNumber === 2
              ? [courseItem(secondCourse, "第二页课程")]
              : [],
        page: pageNumber,
        size: 1,
        total: 2,
        hasNext: pageNumber < 2,
      }),
    });
  });
  await page.route(/\/api\/v1\/materials\/management(?:\?.*)?$/u, async (route) => {
    const url = new URL(route.request().url());
    const pageNumber = Number(url.searchParams.get("page"));
    materialRequests.push({ page: pageNumber, size: url.searchParams.get("size") });
    await route.fulfill({
      status: 200,
      contentType: "application/json",
      body: JSON.stringify({
        items:
          pageNumber === 1
            ? [materialItem(firstMaterial, "第一页资料.pdf")]
            : pageNumber === 2
              ? [materialItem(secondMaterial, "第二页资料.pdf")]
              : [],
        page: pageNumber,
        size: 1,
        total: 2,
      }),
    });
  });

  await page.goto(`${OVERVIEW}/objects`);
  const courseSelect = page.getByLabel("课程", { exact: true });
  const loadMore = page.getByRole("button", { name: "加载下一页", exact: true });
  await expect(loadMore).toBeVisible();
  expect(courseRequests).toEqual([{ page: 1, size: "100" }]);
  expect(materialRequests).toEqual([]);
  await loadMore.click();
  await expect(courseSelect.locator("option", { hasText: "第二页课程" })).toHaveCount(1);
  await courseSelect.selectOption({ label: "第二页课程" });
  await expect(page.getByRole("heading", { name: "课程：第二页课程" })).toBeVisible();
  expect(courseRequests).toEqual([
    { page: 1, size: "100" },
    { page: 2, size: "100" },
  ]);

  await page.getByRole("button", { name: "清除", exact: true }).click();
  await page.getByLabel("对象类型").selectOption("material");
  const materialSelect = page.getByLabel("资料", { exact: true });
  await expect(loadMore).toBeVisible();
  expect(materialRequests).toEqual([{ page: 1, size: "100" }]);
  await loadMore.click();
  await expect(materialSelect.locator("option", { hasText: "第二页资料.pdf" })).toHaveCount(1);
  await materialSelect.selectOption({ label: "第二页资料.pdf" });
  await expect(page.getByRole("heading", { name: "资料：第二页资料.pdf" })).toBeVisible();
  expect(materialRequests).toEqual([
    { page: 1, size: "100" },
    { page: 2, size: "100" },
  ]);
});
