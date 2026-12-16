import { expect, test } from "@playwright/test";
import { mockAdminApi } from "./support/admin-api.mjs";

const USAGE_BASE = "/statistics/model-usage";

async function openModelUsage(page) {
  const server = await mockAdminApi(page);
  server.signInAs("ADMIN");
  await page.goto(USAGE_BASE);
  await expect(page.getByRole("heading", { name: "模型用量", level: 2 })).toBeVisible();
  const calls = page.getByRole("table", { name: "模型调用明细" });
  await expect(calls.locator("tbody tr")).toHaveCount(20);
  return { server, calls };
}

function metric(page, label) {
  return page.locator(".summary-metric").filter({ hasText: label }).locator("dd");
}

function rowByText(calls, text) {
  return calls.locator("tbody tr").filter({ hasText: text });
}

function detailValue(calls, label) {
  return calls.locator(".detail-row").filter({ hasText: label }).locator("dd");
}

async function chartSeriesValues(page, series) {
  return page
    .locator(`figure.daily-chart [data-series="${series}"]`)
    .evaluateAll((bars) => bars.map((bar) => bar.dataset.value));
}

test.describe("模型用量汇总与明细", () => {
  test("同一筛选下分开显示汇总、按模型汇总与分页明细", async ({ page }) => {
    const { calls } = await openModelUsage(page);

    const navigation = page.getByRole("navigation", { name: "管理功能" });
    await expect(navigation.getByRole("link", { name: "统计" })).toHaveAttribute(
      "aria-current",
      "page",
    );
    const subnav = page.getByRole("navigation", { name: "统计子页" });
    await expect(subnav.getByRole("link", { name: /模型用量/ })).toHaveAttribute(
      "aria-current",
      "page",
    );

    await expect(metric(page, "已发送")).toHaveText("25");
    await expect(metric(page, "成功")).toHaveText("22");
    await expect(metric(page, "失败")).toHaveText("1");
    await expect(metric(page, "结果不明")).toHaveText("2");
    await expect(metric(page, "重试")).toHaveText("1");
    await expect(metric(page, "未出站")).toHaveText("1");
    await expect(metric(page, "输入 Token")).toHaveText("616");
    await expect(metric(page, "输出 Token")).toHaveText("17");
    await expect(metric(page, "总 Token")).toHaveText("633");
    await expect(metric(page, "用量未知条数")).toHaveText("3");

    const byModel = page.getByRole("table", { name: "按模型汇总" });
    await expect(byModel.locator("tbody tr")).toHaveCount(3);
    await expect(
      byModel.locator("tbody tr").filter({ hasText: "qwen3.8-flash" }).locator("td").nth(9),
    ).toHaveText("39");
    await expect(
      byModel.locator("tbody tr").filter({ hasText: "qwen3.7-text-embedding-flash" }).first(),
    ).toBeVisible();
    const rerankRow = byModel.locator("tbody tr").filter({ hasText: "qwen3.7-text-rerank" });
    await expect(rerankRow.locator("td").nth(5)).toHaveText("1");
    await expect(rerankRow.locator("td").nth(7)).toHaveText("0");
    await expect(rerankRow.locator("td").nth(8)).toHaveText("0");
    await expect(rerankRow.locator("td").nth(9)).toHaveText("0");
    await expect(rerankRow.locator("td").nth(10)).toHaveText("1");

    const resultChart = page.locator('figure.model-comparison-chart[data-chart="results"]');
    const tokenChart = page.locator('figure.model-comparison-chart[data-chart="tokens"]');
    await expect(resultChart).toHaveAttribute("data-model-count", "3");
    await expect(tokenChart).toHaveAttribute("data-model-count", "3");
    await expect(resultChart).toContainText("调用结果（次数）");
    await expect(tokenChart).toContainText("Token 用量");
    const rerankTokenRow = tokenChart.locator(".model-comparison-row").filter({
      hasText: "qwen3.7-text-rerank",
    });
    await expect(rerankTokenRow).toContainText("用量未知 1 条");
    await expect(rerankTokenRow.locator('[data-series="totalTokens"]')).toHaveAttribute(
      "data-value",
      "0",
    );

    await expect(page.getByText(/共 26 条/)).toBeVisible();
    await expect(calls.locator("tbody tr")).toHaveCount(20);
  });
});

test.describe("模型用量明细与筛选", () => {
  test("Token 按原始映射显示未知、不适用与实报 0", async ({ page }) => {
    const { calls } = await openModelUsage(page);
    await expect(rowByText(calls, "req-embed-0001").locator("td").nth(6)).toHaveText(
      "27 / 不适用 / 27",
    );
    await expect(rowByText(calls, "req-generate-0001").locator("td").nth(6)).toHaveText(
      "22 / 17 / 39",
    );
    await expect(rowByText(calls, "req-rerank-0001").locator("td").nth(6)).toHaveText(
      "0 / 不适用 / 0",
    );
    const failed = rowByText(calls, "失败");
    await expect(failed).toHaveCount(1);
    await expect(failed.locator("td").nth(6)).toHaveText("未知 / 未知 / 未知");
    await expect(failed.locator("td").nth(7)).toHaveText("无");
  });

  test("展开查看内部调用号、是否重试、维度与稳定错误码", async ({ page }) => {
    const { calls } = await openModelUsage(page);
    const embedRow = rowByText(calls, "req-embed-0001");
    await embedRow.getByRole("button", { name: "展开" }).click();
    const expanded = calls.locator("tbody tr").filter({ hasText: "内部调用号" });
    await expect(expanded).toHaveCount(1);
    await expect(detailValue(calls, "内部调用号")).toHaveText(
      "a1000000-0000-4000-8000-000000000001",
    );
    await expect(detailValue(calls, "是否重试")).toHaveText("否");
    await expect(detailValue(calls, "维度")).toHaveText("1024");
    await embedRow.getByRole("button", { name: "收起" }).click();
    await expect(calls.locator("tbody tr").filter({ hasText: "内部调用号" })).toHaveCount(0);

    const retried = rowByText(calls, "req-embed-0002");
    await retried.getByRole("button", { name: "展开" }).click();
    await expect(detailValue(calls, "是否重试")).toContainText("是，重试自");

    const failed = rowByText(calls, "失败");
    await failed.getByRole("button", { name: "展开" }).click();
    await expect(
      calls
        .locator("tbody tr")
        .filter({ hasText: "MODEL_TIMEOUT" })
        .locator(".detail-row")
        .filter({ hasText: "稳定错误码" })
        .locator("dd"),
    ).toHaveText("MODEL_TIMEOUT");
  });

  test("切换筛选回到第 1 页、保留模型选项并更新汇总", async ({ page }) => {
    const { calls } = await openModelUsage(page);
    await page.getByRole("button", { name: "下一页" }).click();
    await expect(page.getByText(/第 2 \/ 2 页/)).toBeVisible();

    await page.getByLabel("用途").selectOption("SEARCH_QUERY");
    await page.getByRole("button", { name: "查询" }).click();
    await expect(page.getByText(/第 1 \/ 1 页，共 4 条/)).toBeVisible();
    await expect(calls.locator("tbody tr")).toHaveCount(4);
    await expect(metric(page, "已发送")).toHaveText("4");
    await expect(metric(page, "未出站")).toHaveText("0");

    const modelSelect = page.getByRole("combobox", { name: /模型/ });
    await modelSelect.selectOption("qwen3.8-flash");
    await page.getByRole("button", { name: "查询" }).click();
    await expect(page.getByText(/共 2 条/)).toBeVisible();
    // The dropdown comes from the unfiltered window, so every model stays selectable.
    await expect(modelSelect.locator("option")).toHaveCount(4);

    await page.getByRole("button", { name: "清除" }).click();
    await expect(page.getByText(/共 26 条/)).toBeVisible();
    await expect(page.getByLabel("用途")).toHaveValue("");
    await expect(page.getByText(/第 1 \/ 2 页/)).toBeVisible();
  });
});

test.describe("模型用量日趋势", () => {
  test("空响应把缺失日补为 0 并保留汇总空态", async ({ page }) => {
    await openModelUsage(page);
    await page.getByLabel("开始时间").fill("2020-01-01T00:00");
    await page.getByLabel("结束时间").fill("2020-01-02T00:00");
    await page.getByRole("button", { name: "查询" }).click();
    await expect(page.getByText("没有符合条件的调用明细。")).toBeVisible();
    await expect(page.getByText("该时间窗没有模型调用。")).toBeVisible();
    await expect(metric(page, "已发送")).toHaveText("0");
    await expect(metric(page, "输入 Token")).toHaveText("0");
    await expect(metric(page, "输出 Token")).toHaveText("0");
    await expect(metric(page, "总 Token")).toHaveText("0");
    const chart = page.locator("figure.daily-chart");
    await expect(chart).toHaveAttribute("data-bucket-count", "1");
    expect(await chartSeriesValues(page, "calls")).toEqual(["0"]);
    expect(await chartSeriesValues(page, "unknown")).toEqual(["0"]);
  });

  test("按北京时间补齐缺失日并保留结果不明图例", async ({ page }) => {
    const server = await mockAdminApi(page);
    server.signInAs("ADMIN");
    await page.route(/\/api\/v1\/admin\/llm-calls\/summary(?:\?|$)/u, async (route) => {
      const url = new URL(route.request().url());
      if (url.searchParams.get("includeDaily") !== "true") {
        await route.fallback();
        return;
      }
      await route.fulfill({
        status: 200,
        contentType: "application/json",
        body: JSON.stringify({
          prepared: 0,
          calls: 3,
          succeeded: 1,
          failed: 1,
          unknown: 1,
          retried: 0,
          tokensIn: 10,
          tokensOut: 0,
          totalTokens: 10,
          unknownUsage: 1,
          byModel: [],
          asOf: "2026-12-03T16:00:00Z",
          daily: [
            {
              bucketFrom: "2026-11-30T16:00:00Z",
              bucketTo: "2026-12-01T16:00:00Z",
              prepared: 0,
              calls: 1,
              succeeded: 1,
              failed: 0,
              unknown: 0,
              retried: 0,
              tokensIn: 10,
              tokensOut: 0,
              totalTokens: 10,
              unknownUsage: 0,
            },
            {
              bucketFrom: "2026-12-02T16:00:00Z",
              bucketTo: "2026-12-03T16:00:00Z",
              prepared: 0,
              calls: 2,
              succeeded: 0,
              failed: 1,
              unknown: 1,
              retried: 0,
              tokensIn: 0,
              tokensOut: 0,
              totalTokens: 0,
              unknownUsage: 1,
            },
          ],
        }),
      });
    });
    await page.goto(USAGE_BASE);
    await page.getByLabel("开始时间").fill("2026-12-01T00:00");
    await page.getByLabel("结束时间").fill("2026-12-04T00:00");
    await page.getByRole("button", { name: "查询" }).click();

    const chart = page.locator("figure.daily-chart");
    await expect(chart).toHaveAttribute("data-bucket-count", "3");
    expect(await chartSeriesValues(page, "calls")).toEqual(["1", "0", "2"]);
    expect(await chartSeriesValues(page, "unknown")).toEqual(["0", "0", "1"]);
    await expect(chart.locator(".daily-chart-tick")).toHaveText(["12-01", "12-02", "12-03"]);
    await expect(chart.locator(".daily-chart-legend")).toContainText("结果不明");
    await expect(chart).toContainText("成功响应中的缺日按 0 补齐");
  });

  test("日趋势窗口超过 31 天时提示缩短且不画图", async ({ page }) => {
    await openModelUsage(page);
    await page.getByLabel("开始时间").fill("2026-12-01T00:00");
    await page.getByLabel("结束时间").fill("2027-01-02T00:00");
    await page.getByRole("button", { name: "查询" }).click();
    await expect(page.getByText("日趋势最多查看 31 天，请缩短时间窗后再查看。")).toBeVisible();
    await expect(page.locator("figure.daily-chart")).toHaveCount(0);
  });
});

test.describe("模型用量明细与筛选", () => {
  test("跨北京午夜的窗口只有未知用量时，汇总为零且明细保留未知", async ({ page }) => {
    const server = await mockAdminApi(page);
    server.signInAs("ADMIN");
    const at = (callId, startedAt) => ({
      ...server.state.modelCalls.find((call) => call.callId === callId),
      startedAt,
    });
    server.state.modelCalls = [
      at(server.modelCallIds.failed, "2026-12-01T15:59:59Z"),
      at(server.modelCallIds.unknown, "2026-12-01T16:00:00Z"),
      // This reported usage is exactly at the exclusive end of the window.
      at(server.modelCallIds.generate, "2026-12-01T16:01:00Z"),
    ];
    await page.goto(USAGE_BASE);
    await page.getByLabel("开始时间").fill("2026-12-01T23:59");
    await page.getByLabel("结束时间").fill("2026-12-02T00:01");
    await page.getByRole("button", { name: "查询" }).click();

    await expect(metric(page, "已发送")).toHaveText("2");
    await expect(metric(page, "结果不明")).toHaveText("1");
    await expect(metric(page, "用量未知条数")).toHaveText("2");
    for (const label of ["输入 Token", "输出 Token", "总 Token"]) {
      await expect(metric(page, label)).toHaveText("0");
    }
    const calls = page.getByRole("table", { name: "模型调用明细" });
    await expect(calls.locator("tbody tr")).toHaveCount(2);
    await expect(rowByText(calls, "失败")).toContainText("未知 / 未知 / 未知");
    await expect(rowByText(calls, "结果不明")).toContainText("未知 / 不适用 / 未知");
    await expect(page.locator(".daily-chart-tick")).toHaveText(["12-01*", "12-02*"]);
    expect(await chartSeriesValues(page, "failed")).toEqual(["1", "0"]);
    expect(await chartSeriesValues(page, "unknown")).toEqual(["0", "1"]);
  });

  test("结束时间不晚于开始时间时拒绝查询", async ({ page }) => {
    await openModelUsage(page);
    await page.getByLabel("开始时间").fill("2026-12-02T00:00");
    await page.getByLabel("结束时间").fill("2026-12-01T00:00");
    await page.getByRole("button", { name: "查询" }).click();
    await expect(page.getByText("结束时间必须晚于开始时间。")).toBeVisible();
  });
});

test.describe("模型用量错误与权限", () => {
  test("依赖不可用时提示稍后重试", async ({ page }) => {
    const server = await mockAdminApi(page);
    server.signInAs("ADMIN");
    server.failOnce("admin", {
      status: 503,
      code: "DEPENDENCY_UNAVAILABLE",
      message: "用量服务暂不可用。",
    });
    await page.goto(USAGE_BASE);
    await expect(page.getByText("服务暂不可用，请稍后重试。")).toBeVisible();
  });

  test("按日趋势失败不画成全零", async ({ page }) => {
    const server = await mockAdminApi(page);
    server.signInAs("ADMIN");
    await page.route(/\/api\/v1\/admin\/llm-calls\/summary(?:\?|$)/u, async (route) => {
      const url = new URL(route.request().url());
      if (url.searchParams.get("includeDaily") === "true") {
        await route.fulfill({
          status: 503,
          contentType: "application/json",
          body: JSON.stringify({
            code: "DEPENDENCY_UNAVAILABLE",
            message: "按日趋势暂不可用。",
          }),
        });
        return;
      }
      await route.fallback();
    });
    await page.goto(USAGE_BASE);
    const section = page.locator(".panel").filter({ hasText: "按日趋势" });
    await expect(section).toContainText("统计暂不可用");
    await expect(section.locator("figure.daily-chart")).toHaveCount(0);
  });

  test("无权限时提示权限不足", async ({ page }) => {
    const server = await mockAdminApi(page);
    server.signInAs("ADMIN");
    server.failOnce("admin", { status: 403, code: "FORBIDDEN", message: "没有权限。" });
    await page.goto(USAGE_BASE);
    await expect(page.getByText("当前账号没有此操作权限。")).toBeVisible();
  });

  test("非管理员不能打开模型用量", async ({ page }) => {
    const server = await mockAdminApi(page);
    server.signInAs("STUDENT");
    await page.goto(USAGE_BASE);
    await expect(page.getByRole("heading", { name: "当前账号无法进入管理端" })).toBeVisible();
  });
});
