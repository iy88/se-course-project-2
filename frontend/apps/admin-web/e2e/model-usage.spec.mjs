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
    await expect(page.getByText("汇总包含所选时间段内所有符合筛选条件的调用。")).toBeVisible();
    await expect(metric(page, "成功")).toHaveText("22");
    await expect(metric(page, "失败")).toHaveText("1");
    await expect(metric(page, "结果不明")).toHaveText("2");
    await expect(metric(page, "重试")).toHaveText("1");
    await expect(metric(page, "未出站")).toHaveText("1");
    await expect(metric(page, "输入 Token")).toHaveText("616");
    await expect(metric(page, "输出 Token")).toHaveText("17");
    await expect(metric(page, "总 Token")).toHaveText("633");
    await expect(metric(page, "用量未知条数")).toHaveText("4");
    await expect(page.getByText(/4 次调用存在用量缺失/)).toBeVisible();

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
    await expect(rerankRow.locator("td").nth(11)).toHaveText("1");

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
    await expect(detailValue(calls, "发送状态")).toHaveText("已发送");
    await expect(detailValue(calls, "缓存命中输入 Token")).toHaveText("未知");
    await expect(detailValue(calls, "维度")).toHaveText("1024");
    await embedRow.getByRole("button", { name: "收起" }).click();
    await expect(calls.locator("tbody tr").filter({ hasText: "内部调用号" })).toHaveCount(0);

    const prepared = rowByText(calls, "未出站");
    await prepared.getByRole("button", { name: "展开" }).click();
    await expect(detailValue(calls, "发送状态")).toHaveText("未出站");
    await prepared.getByRole("button", { name: "收起" }).click();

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
    await modelSelect.selectOption({ label: "qwen3.8-flash（DashScope）" });
    await page.getByRole("button", { name: "查询" }).click();
    await expect(page.getByText(/共 2 条/)).toBeVisible();
    // The dropdown comes from the unfiltered window, so every model stays selectable.
    await expect(modelSelect.locator("option")).toHaveCount(4);

    await page.getByRole("button", { name: "清除" }).click();
    await expect(page.getByText(/共 26 条/)).toBeVisible();
    await expect(page.getByLabel("用途")).toHaveValue("");
    await expect(page.getByText(/第 1 \/ 2 页/)).toBeVisible();
  });

  test("相同模型 ID 的不同供应商作为独立选项筛选并重置分页", checkSharedModelFilters);
});

test.describe("模型用量窗口边界", () => {
  test("无调用返回零，成功趋势仅为空时段补零", async ({ page }) => {
    const server = await mockAdminApi(page);
    server.state.modelCalls = [];
    server.signInAs("ADMIN");
    await page.goto(USAGE_BASE);
    for (const label of [
      "输入 Token",
      "输出 Token",
      "总 Token",
      "缓存命中 Token",
      "用量未知条数",
    ]) {
      await expect(metric(page, label)).toHaveText("0");
    }
    await expect(page.locator('.daily-chart-bar[data-series="calls"][data-value="0"]')).toHaveCount(
      24,
    );
  });

  test("已发送未结束与部分缺报分开，实报零保留", async ({ page }) => {
    const server = await mockAdminApi(page);
    const [first, second] = sharedModelCalls();
    const missing = {
      tokensIn: null,
      tokensOut: null,
      totalTokens: null,
      cacheHitInputTokens: null,
    };
    server.state.modelCalls = [
      { ...first, tokensOut: 0, cacheHitInputTokens: 0, totalTokens: 11 },
      { ...second, ...missing, tokensIn: 3 },
      {
        ...first,
        ...missing,
        callId: "f3000000-0000-4000-8000-000000000007",
        outcome: "PREPARED",
        endedAt: null,
      },
    ];
    server.signInAs("ADMIN");
    await page.goto(USAGE_BASE);
    await expect(metric(page, "已发送未结束")).toHaveText("1");
    await expect(metric(page, "未出站")).toHaveText("0");
    await expect(metric(page, "输入 Token")).toHaveText("14");
    await expect(metric(page, "输出 Token")).toHaveText("0");
    await expect(metric(page, "总 Token")).toHaveText("11");
    await expect(metric(page, "用量未知条数")).toHaveText("1");
    await expect(page.getByText(/1 次调用存在用量缺失/)).toBeVisible();
    await expect(page.locator('.daily-chart-bar[data-series="calls"][data-value="3"]')).toHaveCount(
      1,
    );
  });

  test("汇总和趋势请求失败时不补零", async ({ page }) => {
    const server = await mockAdminApi(page);
    server.signInAs("ADMIN");
    await page.route("**/admin/llm-calls/summary**", (route) =>
      route.fulfill({ status: 503, json: { code: "UNAVAILABLE", message: "统计服务不可用" } }),
    );
    await page.goto(USAGE_BASE);
    await expect(page.getByRole("button", { name: "重试", exact: true })).toHaveCount(2);
    await expect(page.locator(".summary-metric")).toHaveCount(0);
    await expect(page.locator(".daily-chart-bar")).toHaveCount(0);
  });
});

test.describe("模型用量缺报与零值", () => {
  test("成功出站但供应商缺用量时汇总和图表不显示零", async ({ page }) => {
    const server = await mockAdminApi(page);
    const [first] = sharedModelCalls();
    server.state.modelCalls.push({
      ...first,
      purpose: "QA_GENERATION",
      tokensIn: null,
      tokensOut: null,
      totalTokens: null,
      cacheHitInputTokens: null,
    });
    server.signInAs("ADMIN");
    await page.goto(USAGE_BASE);
    await page.getByLabel("用途").selectOption("QA_GENERATION");
    await page.getByRole("button", { name: "查询" }).click();
    await expect(metric(page, "用量未知条数")).toHaveText("1");
    await expect(metric(page, "总 Token")).toHaveText("未报告");
    await expect(page.locator('[data-chart="tokens"] [data-series="totalTokens"]')).toHaveAttribute(
      "data-value",
      "",
    );
    await expect(page.locator('[data-chart="tokens"] .model-comparison-fill')).toHaveCount(0);
  });

  test("按问答用途查看实际发送和缓存命中，零与未知分开", async ({ page }) => {
    const server = await mockAdminApi(page);
    await page.setViewportSize({ width: 390, height: 850 });
    const [first, second] = sharedModelCalls();
    server.state.modelCalls.push(
      { ...first, purpose: "QA_GENERATION", cacheHitInputTokens: 0 },
      {
        ...second,
        purpose: "QA_PLAN",
        sentAt: null,
        providerRequestId: null,
        outcome: "UNKNOWN",
        tokensIn: null,
        tokensOut: null,
        totalTokens: null,
      },
    );
    server.signInAs("ADMIN");
    await page.goto(USAGE_BASE);
    const calls = page.getByRole("table", { name: "模型调用明细" });
    for (const [purpose, label, cache, sent] of [
      ["QA_GENERATION", "回答生成", "0", "已发送"],
      ["QA_PLAN", "检索规划", "未知", "未确认"],
    ]) {
      await page.getByLabel("用途").selectOption(purpose);
      await page.getByRole("button", { name: "查询" }).click();
      await expect(calls.locator("tbody tr")).toHaveCount(1);
      await expect(metric(page, "缓存命中 Token")).toHaveText("0");
      await expect(metric(page, "已发送")).toHaveText(sent === "已发送" ? "1" : "0");
      if (sent === "未确认") await expect(metric(page, "已授权未确认")).toHaveText("1");
      await rowByText(calls, label).getByRole("button", { name: "展开" }).click();
      await expect(detailValue(calls, "缓存命中输入 Token")).toHaveText(cache);
      await expect(detailValue(calls, "发送状态")).toHaveText(sent);
      const detail = detailValue(calls, "发送状态");
      const bounds = await detail.boundingBox();
      expect(bounds.x).toBeGreaterThanOrEqual(0);
      expect(bounds.x + bounds.width).toBeLessThanOrEqual(390);
      expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(
        390,
      );
    }
  });
});

function sharedModelCalls() {
  const now = Date.now();
  return [
    {
      callId: "a3000000-0000-4000-8000-000000000001",
      provider: "ProviderA",
      model: "shared-model",
      operation: "GENERATION",
      purpose: "SEARCH_QUERY",
      outcome: "SUCCEEDED",
      latencyMs: 120,
      inputCount: 1,
      dimensions: null,
      tokensIn: 11,
      tokensOut: 2,
      totalTokens: 13,
      providerRequestId: "req-provider-a",
      errorCode: null,
      retryOfCallId: null,
      startedAt: new Date(now - 60_000).toISOString(),
      sentAt: new Date(now - 60_000).toISOString(),
      endedAt: new Date(now - 59_880).toISOString(),
      cacheHitInputTokens: 4,
    },
    {
      callId: "a3000000-0000-4000-8000-000000000002",
      provider: "ProviderB",
      model: "shared-model",
      operation: "GENERATION",
      purpose: "SEARCH_QUERY",
      outcome: "SUCCEEDED",
      latencyMs: 140,
      inputCount: 1,
      dimensions: null,
      tokensIn: 21,
      tokensOut: 3,
      totalTokens: 24,
      providerRequestId: "req-provider-b",
      errorCode: null,
      retryOfCallId: null,
      startedAt: new Date(now - 90_000).toISOString(),
      sentAt: new Date(now - 90_000).toISOString(),
      endedAt: new Date(now - 89_860).toISOString(),
      cacheHitInputTokens: null,
    },
  ];
}

async function checkSharedModelFilters({ page }) {
  const usageRequests = [];
  page.on("request", (request) => {
    const url = new URL(request.url());
    if (
      url.pathname === "/api/v1/admin/llm-calls" ||
      url.pathname === "/api/v1/admin/llm-calls/summary"
    ) {
      usageRequests.push(Object.fromEntries(url.searchParams));
    }
  });
  const server = await mockAdminApi(page);
  server.state.modelCalls.push(...sharedModelCalls());
  server.signInAs("ADMIN");
  await page.goto(USAGE_BASE);
  const calls = page.getByRole("table", { name: "模型调用明细" });
  await expect(calls.locator("tbody tr")).toHaveCount(20);
  await expect(page.getByText(/第 1 \/ 2 页/)).toBeVisible();
  await page.getByRole("button", { name: "下一页" }).click();
  await expect(page.getByText(/第 2 \/ 2 页/)).toBeVisible();

  const modelSelect = page.getByRole("combobox", { name: /模型/ });
  await expect(modelSelect.locator("option")).toHaveCount(6);
  const sharedOptions = modelSelect.locator("option").filter({ hasText: "shared-model" });
  await expect(sharedOptions).toHaveCount(2);
  await expect(sharedOptions.nth(0)).toHaveText("shared-model（ProviderA）");
  await expect(sharedOptions.nth(1)).toHaveText("shared-model（ProviderB）");

  await modelSelect.selectOption({ label: "shared-model（ProviderA）" });
  await page.getByRole("button", { name: "查询" }).click();
  await expect(page.getByText(/第 1 \/ 1 页，共 1 条/)).toBeVisible();
  await expect(rowByText(calls, "req-provider-a")).toHaveCount(1);
  await expect(rowByText(calls, "req-provider-b")).toHaveCount(0);
  await expect(metric(page, "已发送")).toHaveText("1");
  await expect(metric(page, "总 Token")).toHaveText("13");
  await expect(metric(page, "缓存命中 Token")).toHaveText("4");
  await expect(modelSelect.locator("option")).toHaveCount(6);

  const pairRequests = usageRequests.filter(
    (query) => query.provider === "ProviderA" && query.model === "shared-model",
  );
  expect(pairRequests.some((query) => query.includeDaily === "true")).toBe(true);
  expect(pairRequests.some((query) => query.page === "1" && query.size === "20")).toBe(true);
  expect(
    pairRequests.some(
      (query) =>
        query.includeDaily === undefined && query.page === undefined && query.size === undefined,
    ),
  ).toBe(true);
  expect(
    usageRequests.some(
      (query) =>
        query.provider === undefined &&
        query.model === undefined &&
        query.purpose === undefined &&
        query.outcome === undefined &&
        query.page === undefined &&
        query.includeDaily === undefined,
    ),
  ).toBe(true);

  await modelSelect.selectOption({ label: "shared-model（ProviderB）" });
  await page.getByRole("button", { name: "查询" }).click();
  await expect(page.getByText(/第 1 \/ 1 页，共 1 条/)).toBeVisible();
  await expect(rowByText(calls, "req-provider-b")).toHaveCount(1);
  await expect(rowByText(calls, "req-provider-a")).toHaveCount(0);
  await expect(metric(page, "总 Token")).toHaveText("24");
  await expect(modelSelect.locator("option")).toHaveCount(6);

  await page.getByRole("button", { name: "清除" }).click();
  await expect(page.getByText(/第 1 \/ 2 页，共 28 条/)).toBeVisible();
  await page.getByRole("button", { name: "下一页" }).click();
  await expect(page.getByText(/第 2 \/ 2 页/)).toBeVisible();
  await page.getByRole("button", { name: "清除" }).click();
  await expect(page.getByText(/第 1 \/ 2 页/)).toBeVisible();
  await expect(page.getByLabel("用途")).toHaveValue("");
}
