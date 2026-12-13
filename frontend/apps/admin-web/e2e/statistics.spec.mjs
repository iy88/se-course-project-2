import { expect, test } from "@playwright/test";
import { mockAdminApi } from "./support/admin-api.mjs";

const STATISTICS_BASE = "/statistics";

function metric(page, label) {
  return page
    .locator(".summary-metric")
    .filter({ has: page.getByText(label, { exact: true }) })
    .locator("dd");
}

async function openStatistics(page) {
  const server = await mockAdminApi(page);
  server.signInAs("ADMIN");
  await page.goto(STATISTICS_BASE);
  await expect(page.getByRole("heading", { name: "统计", level: 2 })).toBeVisible();
  await expect(page.getByText(/统计读取时间/)).toBeVisible();
  return server;
}

async function expectFeedbackMetrics(page) {
  await expect(metric(page, "反馈总数")).toHaveText("42");
  await expect(metric(page, "待处理")).toHaveText("5");
  await expect(metric(page, "处理中")).toHaveText("9");
  await expect(metric(page, "已回复")).toHaveText("28");
  await expect(metric(page, "平均回复耗时")).toHaveText("1.5 小时");
  await expect(metric(page, "异议次数")).toHaveText("3");
  await expect(metric(page, "兜底次数")).toHaveText("2");
}

async function expectLearningMetrics(page) {
  await expect(metric(page, "活跃学生")).toHaveText("213");
  await expect(metric(page, "课程访问")).toHaveText("1,204");
  await expect(metric(page, "节访问")).toHaveText("3,876");
  await expect(metric(page, "资料访问")).toHaveText("2,540");
  await expect(metric(page, "提问")).toHaveText("0");
}

async function expectLlmMetrics(page) {
  await expect(metric(page, "未出站")).toHaveText("4");
  await expect(metric(page, "已发送")).toHaveText("701");
  await expect(metric(page, "成功")).toHaveText("688");
  await expect(metric(page, "失败")).toHaveText("10");
  await expect(metric(page, "结果不明")).toHaveText("3");
  await expect(metric(page, "重试")).toHaveText("9");
  await expect(metric(page, "用量未知条数")).toHaveText("3");
  await expect(metric(page, "输入 Token")).toHaveText("1,240,000");
  await expect(metric(page, "输出 Token")).toHaveText("310,000");
  await expect(metric(page, "总 Token")).toHaveText("1,554,200");
}

test.describe("管理员统计", () => {
  test("默认近 7 天加载成功并显示读取时间", async ({ page }) => {
    const server = await openStatistics(page);

    const navigation = page.getByRole("navigation", { name: "管理功能" });
    await expect(navigation.getByRole("link", { name: "统计" })).toHaveAttribute(
      "aria-current",
      "page",
    );

    await expectFeedbackMetrics(page);
    await expectLearningMetrics(page);
    await expectLlmMetrics(page);

    await expect(page.getByText("统计读取时间 2026-12-07 10:00")).toBeVisible();
    expect(server.state.statisticsRequests.at(-1)).toEqual({
      period: "7d",
      objectType: null,
      objectId: null,
    });
  });

  test("切换周期、对象类型与对象 ID 后按所选条件查询", async ({ page }) => {
    const server = await openStatistics(page);

    await page.getByLabel("周期").selectOption("30d");
    await page.getByRole("button", { name: "查询" }).click();
    await expect(metric(page, "活跃学生")).toHaveText("512");
    await expect(metric(page, "平均回复耗时")).toHaveText("2.3 天");
    expect(server.state.statisticsRequests.at(-1)).toEqual({
      period: "30d",
      objectType: null,
      objectId: null,
    });

    // The identifier field opens only after a type is chosen.
    await expect(page.getByLabel("对象 ID")).toBeDisabled();
    const objectId = server.statisticsObjectIds.course;
    await page.getByLabel("对象类型").selectOption("course");
    await expect(page.getByLabel("对象 ID")).toBeEnabled();
    await page.getByLabel("对象 ID").fill(objectId);
    await page.getByRole("button", { name: "查询" }).click();
    await expect(page.getByText(`课程：${objectId}`)).toBeVisible();
    await expect(metric(page, "累计学生数")).toHaveText("128");
    await expect(metric(page, "周期访问量")).toHaveText("2,560");
    expect(server.state.statisticsRequests.at(-1)).toEqual({
      period: "30d",
      objectType: "course",
      objectId,
    });
  });

  test("清除回到默认周期且不再带对象维度", async ({ page }) => {
    const server = await openStatistics(page);

    await page.getByLabel("周期").selectOption("30d");
    await page.getByLabel("对象类型").selectOption("section");
    await page.getByLabel("对象 ID").fill(server.statisticsObjectIds.section);
    await page.getByRole("button", { name: "查询" }).click();
    await expect(metric(page, "累计学生数")).toHaveText("64");

    await page.getByRole("button", { name: "清除" }).click();
    await expect(metric(page, "反馈总数")).toHaveText("42");
    await expect(page.getByText(/未选择单个对象/)).toBeVisible();
    await expect(page.getByLabel("周期")).toHaveValue("7d");
    await expect(page.getByLabel("对象类型")).toHaveValue("");
    await expect(page.getByLabel("对象 ID")).toHaveValue("");
    await expect(page.getByLabel("对象 ID")).toBeDisabled();
    expect(server.state.statisticsRequests.at(-1)).toEqual({
      period: "7d",
      objectType: null,
      objectId: null,
    });
  });

  test("未选择对象维度时不显示 0，UUID 在本地校验", async ({ page }) => {
    const server = await openStatistics(page);

    await expect(page.getByText(/未选择单个对象/)).toBeVisible();
    await expect(
      page
        .locator(".summary-metric")
        .filter({ has: page.getByText("累计学生数", { exact: true }) }),
    ).toHaveCount(0);
    const requested = server.state.statisticsRequests.length;

    await page.getByLabel("对象类型").selectOption("course");
    await page.getByRole("button", { name: "查询" }).click();
    await expect(page.getByText("选择对象类型后请填写对象 ID。")).toBeVisible();
    expect(server.state.statisticsRequests).toHaveLength(requested);

    await page.getByLabel("对象 ID").fill("not-a-uuid");
    await page.getByRole("button", { name: "查询" }).click();
    await expect(page.getByText("对象 ID 需为 UUID 格式。")).toBeVisible();
    expect(server.state.statisticsRequests).toHaveLength(requested);

    // Dropping the type drops its identifier, so the next query has no dimension again.
    await page.getByLabel("对象类型").selectOption("");
    await expect(page.getByLabel("对象 ID")).toHaveValue("");
    await expect(page.getByLabel("对象 ID")).toBeDisabled();
  });

  test("Token 与平均回复耗时缺失时显示未知", async ({ page }) => {
    const server = await openStatistics(page);

    await page.getByLabel("对象类型").selectOption("material");
    await page.getByLabel("对象 ID").fill(server.statisticsObjectIds.material);
    await page.getByRole("button", { name: "查询" }).click();

    await expect(page.getByText(`资料：${server.statisticsObjectIds.material}`)).toBeVisible();
    await expect(metric(page, "平均回复耗时")).toHaveText("未知");
    await expect(metric(page, "输入 Token")).toHaveText("未知");
    await expect(metric(page, "输出 Token")).toHaveText("未知");
    await expect(metric(page, "总 Token")).toHaveText("未知");
    await expect(metric(page, "资料访问")).toHaveText("2,540");
    await expect(metric(page, "累计学生数")).toHaveText("96");
  });
});

test.describe("管理员统计的错误与权限", () => {
  test("统计依赖不可用时整页不可用且不显示 0", async ({ page }) => {
    const server = await mockAdminApi(page);
    server.signInAs("ADMIN");
    server.failOnce("admin", {
      status: 503,
      code: "DEPENDENCY_UNAVAILABLE",
      message: "统计服务暂不可用。",
    });
    await page.goto(STATISTICS_BASE);

    await expect(page.getByText("统计暂不可用，请稍后重试。")).toBeVisible();
    await expect(page.getByRole("button", { name: "重试" })).toBeVisible();
    await expect(page.locator(".summary-metric")).toHaveCount(0);
    await expect(page.getByText("0", { exact: true })).toHaveCount(0);

    // The injected outage is one-shot, so the retry reads the report again.
    await page.getByRole("button", { name: "重试" }).click();
    await expect(metric(page, "反馈总数")).toHaveText("42");
  });

  test("筛选被拒绝时给出可读提示", async ({ page }) => {
    const server = await mockAdminApi(page);
    server.signInAs("ADMIN");
    server.failOnce("admin", {
      status: 400,
      code: "INVALID_REQUEST",
      message: "统计筛选条件无效。",
    });
    await page.goto(STATISTICS_BASE);
    await expect(page.getByText("筛选条件无效，请检查后重试。")).toBeVisible();
    await expect(page.locator(".summary-metric")).toHaveCount(0);

    // The double rejects an unsupported period the same way the published contract does.
    const status = await page.evaluate(
      async () =>
        (await fetch("/api/v1/admin/statistics?period=9d", { credentials: "include" })).status,
    );
    expect(status).toBe(400);
  });

  test("无权限时提示权限不足", async ({ page }) => {
    const server = await mockAdminApi(page);
    server.signInAs("ADMIN");
    server.failOnce("admin", { status: 403, code: "FORBIDDEN", message: "没有权限。" });
    await page.goto(STATISTICS_BASE);
    await expect(page.getByText("当前账号没有此操作权限。")).toBeVisible();
    await expect(page.locator(".summary-metric")).toHaveCount(0);
  });

  test("非管理员不能打开统计页", async ({ page }) => {
    const server = await mockAdminApi(page);
    server.signInAs("STUDENT");
    await page.goto(STATISTICS_BASE);
    await expect(page.getByRole("heading", { name: "当前账号无法进入管理端" })).toBeVisible();
  });
});
