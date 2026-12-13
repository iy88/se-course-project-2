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
  test("四张卡片独立读取并显示各自口径", async ({ page }) => {
    await open(page, OVERVIEW);

    await expect(page.getByRole("heading", { name: "统计概览", level: 2 })).toBeVisible();
    const cards = page.locator(".statistics-card");
    await expect(cards).toHaveCount(4);
    await expect(page.getByRole("article", { name: "活跃学生" })).toContainText("213");
    await expect(page.getByRole("article", { name: "待处理纠错" })).toContainText("5");
    await expect(page.getByRole("article", { name: "模型调用 / 失败" })).toContainText("失败");
    await expect(page.getByText(/分桶按 UTC 自然日切分/)).toBeVisible();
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
    await page.getByRole("button", { name: "近 30 天" }).click();

    await expect
      .poll(() => server.state.statisticsRequests.some((row) => row.period === "30d"))
      .toBe(true);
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
  });
});

test.describe("对象统计", () => {
  test("深链带入对象并显示累计人数与日趋势", async ({ page }) => {
    const server = await mockAdminApi(page);
    server.signInAs("ADMIN");
    const courseId = server.statisticsObjectIds.course;
    await page.goto(`${OVERVIEW}/objects?objectType=course&objectId=${courseId}`);

    await expect(page.getByRole("heading", { name: "对象统计", level: 2 })).toBeVisible();
    await expect(page.getByText("128")).toBeVisible();
    await expect(page.getByText("640")).toBeVisible();
    await expect(page.locator("figure.daily-chart")).toHaveCount(1);
  });

  test("对象不可见时提示", async ({ page }) => {
    const server = await mockAdminApi(page);
    server.signInAs("ADMIN");
    await page.goto(
      `${OVERVIEW}/objects?objectType=course&objectId=${server.statisticsObjectIds.missing}`,
    );

    await expect(page.getByRole("alert")).toContainText("对象不存在");
  });

  test("错误的对象 ID 在本地被拦下", async ({ page }) => {
    await open(page, `${OVERVIEW}/objects`);
    await page.getByLabel("对象 ID").fill("not-a-uuid");
    await page.getByRole("button", { name: "查询" }).click();

    await expect(page.getByRole("alert")).toContainText("请输入有效的对象 ID");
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
