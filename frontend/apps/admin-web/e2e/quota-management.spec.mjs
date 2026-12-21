import { expect, test } from "@playwright/test";
import { mockAdminApi } from "./support/admin-api.mjs";
const policy = {
  revision: 7,
  fiveHourCostLimit: 10,
  sevenDayCostLimit: 80,
  pricingVersion: "standard",
  globalResetEpoch: 3,
  costUnit: "CREDIT",
  updatedAt: "2026-12-18T09:05:00Z",
};
const windowView = {
  limit: 10,
  settledCost: 4,
  reservedCost: 1,
  remainingCost: 5,
  windowStartedAt: "2026-12-19T01:00:00Z",
  windowEndsAt: "2026-12-19T06:00:00Z",
};
const summary = {
  quotaState: "ACTIVE",
  fiveHour: windowView,
  sevenDay: { ...windowView, limit: 80, remainingCost: 75, windowEndsAt: "2026-12-26T01:00:00Z" },
  lastConsumedAt: "2026-12-19T01:30:00Z",
};
async function setup(page) {
  const server = await mockAdminApi(page);
  server.signInAs("ADMIN");
  for (const account of server.state.accounts)
    account.quotaSummary = account.role === "ADMIN" ? { quotaState: "EXEMPT" } : summary;
  const writes = [];
  await page.route("**/admin/llm-quota-*", (route) => {
    const req = route.request();
    if (req.method() === "GET") return route.fulfill({ json: policy });
    writes.push({ key: req.headers()["idempotency-key"], body: req.postDataJSON() });
    return route.fulfill({
      json: {
        resetId: "reset-1",
        globalResetEpoch: 4,
        affectedAccounts: 2,
        effectiveAt: policy.updatedAt,
      },
    });
  });
  await page.goto("/accounts");
  await expect(page.locator("tbody tr")).toHaveCount(20);
  return { server, writes };
}
async function capture(page, name) {
  if (process.env.QUOTA_SCREEN_DIR)
    await page.screenshot({ path: `${process.env.QUOTA_SCREEN_DIR}/${name}.png` });
}
const button = (page, name) => page.getByRole("button", { name, exact: true });
test("仅重置本页所选，过期后清除选择", async ({ page }) => {
  const { writes } = await setup(page);
  await capture(page, "accounts");
  const boxes = page.locator("tbody input:enabled");
  await boxes.first().check();
  await boxes.nth(1).check();
  await button(page, "重置所选额度").click();
  await page.getByLabel("操作原因").fill("恢复学习额度");
  await button(page, "下一步").click();
  await capture(page, "selected");
  await button(page, "确认重置").click();
  await expect(page.getByText(/已重置 2 个账号/)).toBeVisible();
  expect(writes[0].body.accountIds).toHaveLength(2);
  expect(writes[0].body.expectedPolicyRevision).toBe(7);
  expect(writes[0].key).toBeTruthy();
  await page.route("**/admin/llm-quota-resets", (route) =>
    route.fulfill({ status: 409, json: { code: "ACCOUNT_SELECTION_STALE", message: "stale" } }),
  );
  await boxes.first().check();
  await button(page, "重置所选额度").click();
  await page.getByLabel("操作原因").fill("核对选择");
  await button(page, "下一步").click();
  await button(page, "确认重置").click();
  await expect(page.locator("dialog [role=alert]")).toBeVisible();
  await capture(page, "stale");
  await button(page, "刷新后重新核对").click();
  await expect(button(page, "重置所选额度")).toBeDisabled();
});
test("全量重置需要精确文字，窄屏无页面溢出", async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 844 });
  const { writes } = await setup(page);
  await capture(page, "narrow");
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(390);
  const trigger = button(page, "重置全部额度");
  await trigger.focus();
  await page.keyboard.press("Enter");
  await expect(button(page, "取消")).toBeFocused();
  const warning = page.getByRole("dialog").getByText(/共 [0-9]+ 个学生和教师账号.*不可撤销/);
  await expect(warning).toBeVisible();
  await page.keyboard.press("Escape");
  await expect(trigger).toBeFocused();
  await page.keyboard.press("Enter");
  await page.getByLabel("操作原因").fill("新学期");
  await page.getByLabel(/输入 RESET/).fill("wrong");
  await button(page, "下一步").click();
  await expect(button(page, "确认重置")).toHaveCount(0);
  await page.getByLabel(/输入 RESET/).fill("RESET_ALL_USERS");
  await button(page, "下一步").click();
  await expect(warning).toBeVisible();
  await capture(page, "all");
  await button(page, "确认重置").click();
  await expect(page.getByText(/已重置全部账号/)).toBeVisible();
  expect(writes[0].body).toEqual({
    scope: "ALL",
    expectedPolicyRevision: 7,
    reason: "新学期",
    confirmation: "RESET_ALL_USERS",
  });
});
test("策略二次确认及个人用量详情", async ({ page }) => {
  const { server, writes } = await setup(page);
  await button(page, "额度策略").click();
  await page.getByLabel("5 小时额度").fill("12");
  await page.getByLabel("操作原因").fill("调整学生额度");
  await capture(page, "policy");
  await button(page, "下一步").click();
  await expect(page.getByRole("dialog").getByText(/重置全部账号额度.*不可撤销/)).toBeVisible();
  expect(writes).toHaveLength(0);
  await button(page, "确认更新并重置").click();
  await expect(page.getByText(/已更新策略并重置/)).toBeVisible();
  expect(writes[0].body.fiveHourCostLimit).toBe(12);
  const accountId = server.accountIds.student;
  await page.route("**/accounts/*/llm-quota", (route) =>
    route.fulfill({
      json: {
        ...summary,
        accountId,
        policyRevision: 7,
        globalResetEpoch: 3,
        accountResetEpoch: 2,
        rawUsage: { attempts: 3, totalTokens: 550, unknownUsageAttempts: 1 },
        debtCost: 0,
        usageByStage: [],
        usageByModel: [],
        recentResets: [],
      },
    }),
  );
  await page.goto(`/accounts/${accountId}`);
  await expect(page.getByText("550")).toBeVisible();
  await expect(page.locator(".budget-detail")).toContainText("最近使用 2026/12/19 09:30");
  await page.locator(".budget-detail").scrollIntoViewIfNeeded();
  await capture(page, "detail");
});
test("暂无调用时显示确定的零次数，未计量的 Token 仍显示未知", async ({ page }) => {
  const { server } = await setup(page);
  const accountId = server.accountIds.student;
  const empty = {
    limit: 10,
    remainingCost: 10,
    reservedCost: 0,
    settledCost: 0,
    windowStartedAt: null,
    windowEndsAt: null,
  };
  await page.route("**/accounts/*/llm-quota", (route) =>
    route.fulfill({
      json: {
        accountId,
        quotaMode: "STUDENT_OR_TEACHER",
        policyRevision: 7,
        globalResetEpoch: 3,
        accountResetEpoch: 1,
        fiveHour: empty,
        sevenDay: { ...empty, limit: 80, remainingCost: 80 },
        lastConsumedAt: null,
        rawUsage: { attempts: 0, unknownUsageAttempts: 0, totalTokens: null },
        debtCost: 0,
        usageByStage: [],
        usageByModel: [],
        recentResets: [],
      },
    }),
  );
  await page.goto(`/accounts/${accountId}`);
  const detail = page.locator(".budget-detail");
  const value = (label) =>
    detail.locator(".budget-facts div").filter({ hasText: label }).locator("dd");
  await expect(value("调用次数")).toHaveText("0");
  await expect(value("用量未知次数")).toHaveText("0");
  await expect(value("总 Token")).toHaveText("未知");
  await detail.scrollIntoViewIfNeeded();
  await capture(page, "zero-counts");
});
test("额度筛选与排序发送真实查询条件，翻页和筛选后清除原选择", async ({ page }) => {
  await setup(page);
  await expect(
    page.locator('td[data-field="最近使用"]').filter({ hasText: "2026/12/19 09:30" }).first(),
  ).toBeVisible();
  const boxes = page.locator("tbody input:enabled");
  await boxes.first().check();
  await button(page, "下一页").click();
  await expect(button(page, "重置所选额度")).toBeDisabled();
  await boxes.first().check();
  await page.locator("select[name=quotaState]").selectOption("UNSTARTED");
  await page.locator("select[name=hasActiveQuotaWindow]").selectOption("false");
  const nextRequest = () =>
    page.waitForRequest((req) => new URL(req.url()).pathname.endsWith("/admin/accounts"));
  const filtered = nextRequest();
  await button(page, "查询").click();
  const params = new URL((await filtered).url()).searchParams;
  expect(params.get("quotaState")).toBe("UNSTARTED");
  expect(params.get("hasActiveQuotaWindow")).toBe("false");
  expect(params.get("page")).toBe("1");
  await expect(button(page, "重置所选额度")).toBeDisabled();
  const sorted = nextRequest();
  await button(page, "7 天降序").click();
  expect(new URL((await sorted).url()).searchParams.get("sort")).toBe("sevenDayUsed,desc");
  const recent = nextRequest();
  await button(page, "最近使用降序").click();
  expect(new URL((await recent).url()).searchParams.get("sort")).toBe("lastActivityAt,desc");
});
test("额度摘要为空时不沿用之前的用量和时间", async ({ page }) => {
  const { server } = await setup(page);
  const student = server.state.accounts.find(
    (item) => item.accountId === server.accountIds.student,
  );
  const row = page.locator("tbody tr").filter({ hasText: student.email });
  const recent = row.locator('td[data-field="最近使用"]');
  await expect(recent).toHaveText("2026/12/19 09:30");
  student.quotaSummary = null;
  await page.reload();
  await expect(row.locator('td[data-field="额度状态"]')).toHaveText("未知");
  await expect(recent).toHaveText("—");
  await capture(page, "unknown");
});
test("策略更新的网络重试保持幂等键和原始版本", async ({ page }) => {
  const { writes } = await setup(page);
  let original;
  await page.route("**/admin/llm-quota-policy", (route) => {
    const req = route.request();
    if (req.method() === "GET" || original) return route.fallback();
    original = { key: req.headers()["idempotency-key"], body: req.postDataJSON() };
    return route.abort();
  });
  await button(page, "额度策略").click();
  await page.getByLabel("7 天额度").fill("90");
  await page.getByLabel("操作原因").fill("课程扩容");
  await button(page, "下一步").click();
  await button(page, "确认更新并重置").click();
  await expect(page.locator("dialog [role=alert]")).toBeVisible();
  await button(page, "确认更新并重置").click();
  await expect(page.getByText(/已更新策略并重置/)).toBeVisible();
  expect(writes[0]).toEqual(original);
  expect(original.body.expectedRevision).toBe(7);
});
