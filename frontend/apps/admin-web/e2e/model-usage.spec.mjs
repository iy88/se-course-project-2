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

    await expect(metric(page, "已发送")).toHaveText("24");
    await expect(metric(page, "成功")).toHaveText("22");
    await expect(metric(page, "失败")).toHaveText("1");
    await expect(metric(page, "结果不明")).toHaveText("1");
    await expect(metric(page, "重试")).toHaveText("1");
    await expect(metric(page, "未出站")).toHaveText("1");
    await expect(metric(page, "已知输入 Token")).toHaveText("616");
    await expect(metric(page, "已知输出 Token")).toHaveText("17");
    await expect(metric(page, "已知总 Token")).toHaveText("633");
    await expect(metric(page, "用量未知条数")).toHaveText("2");

    const byModel = page.getByRole("table", { name: "按模型汇总" });
    await expect(byModel.locator("tbody tr")).toHaveCount(3);
    await expect(
      byModel.locator("tbody tr").filter({ hasText: "qwen3.8-flash" }).locator("td").nth(9),
    ).toHaveText("39");
    await expect(
      byModel.locator("tbody tr").filter({ hasText: "qwen3.7-text-embedding-flash" }).first(),
    ).toBeVisible();

    await expect(page.getByText(/共 25 条/)).toBeVisible();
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
    await expect(page.getByText(/第 1 \/ 1 页，共 3 条/)).toBeVisible();
    await expect(calls.locator("tbody tr")).toHaveCount(3);
    await expect(metric(page, "已发送")).toHaveText("3");
    await expect(metric(page, "未出站")).toHaveText("0");

    const modelSelect = page.getByRole("combobox", { name: /模型/ });
    await modelSelect.selectOption("qwen3.8-flash");
    await page.getByRole("button", { name: "查询" }).click();
    await expect(page.getByText(/共 2 条/)).toBeVisible();
    // The dropdown comes from the unfiltered window, so every model stays selectable.
    await expect(modelSelect.locator("option")).toHaveCount(4);

    await page.getByRole("button", { name: "清除" }).click();
    await expect(page.getByText(/共 25 条/)).toBeVisible();
    await expect(page.getByLabel("用途")).toHaveValue("");
    await expect(page.getByText(/第 1 \/ 2 页/)).toBeVisible();
  });

  test("空时间窗显示空态与未知合计", async ({ page }) => {
    await openModelUsage(page);
    await page.getByLabel("开始时间").fill("2020-01-01T00:00");
    await page.getByLabel("结束时间").fill("2020-01-02T00:00");
    await page.getByRole("button", { name: "查询" }).click();
    await expect(page.getByText("没有符合条件的调用明细。")).toBeVisible();
    await expect(page.getByText("该时间窗没有模型调用。")).toBeVisible();
    await expect(metric(page, "已发送")).toHaveText("0");
    await expect(metric(page, "已知总 Token")).toHaveText("未知");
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
