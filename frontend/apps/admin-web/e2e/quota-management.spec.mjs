import { expect, test } from "@playwright/test";
import { mockAdminApi } from "./support/admin-api.mjs";

const ADMIN_ID = "11111111-1111-4111-8111-111111111111";
const policy = {
  revision: 7,
  fiveHourCostLimit: 10,
  sevenDayCostLimit: 80,
  pricingVersion: "standard",
  globalResetEpoch: 3,
  costUnit: "CREDIT",
  updatedAt: "2026-12-18T09:05:00Z",
  updatedBy: { accountId: ADMIN_ID, displayName: "示例管理员" },
  source: "ADMIN",
};

function windowView(overrides = {}) {
  return {
    limit: 10,
    settledCost: 4,
    reservedCost: 1,
    remainingCost: 5,
    windowStartedAt: "2026-12-19T01:00:00Z",
    windowEndsAt: "2026-12-19T06:00:00Z",
    quotaWindowState: "ACTIVE",
    ...overrides,
  };
}

const unstartedWindow = {
  limit: 10,
  settledCost: 0,
  reservedCost: 0,
  remainingCost: 10,
  windowStartedAt: null,
  windowEndsAt: null,
  quotaWindowState: "UNSTARTED",
};

function summary(accountResetEpoch = 1, overrides = {}) {
  return {
    quotaMode: "STUDENT_OR_TEACHER",
    quotaState: "ACTIVE",
    policyRevision: 7,
    globalResetEpoch: 3,
    accountResetEpoch,
    fiveHour: windowView(),
    sevenDay: windowView({
      limit: 80,
      remainingCost: 75,
      windowEndsAt: "2026-12-26T01:00:00Z",
    }),
    lastConsumedAt: "2026-12-19T01:30:00Z",
    ...overrides,
  };
}

function exemptSummary() {
  return {
    quotaMode: "ADMIN_EXEMPT",
    quotaState: "EXEMPT",
    policyRevision: 7,
    globalResetEpoch: 3,
    accountResetEpoch: 0,
    fiveHour: { ...unstartedWindow, limit: 10 },
    sevenDay: { ...unstartedWindow, limit: 80, remainingCost: 80 },
    lastConsumedAt: null,
  };
}

function seedSummaries(server) {
  for (const account of server.state.accounts) {
    if (account.role === "ADMIN") {
      account.quotaSummary = exemptSummary();
      continue;
    }
    const epoch =
      account.accountId === server.accountIds.student
        ? 2
        : account.accountId === server.accountIds.teacher
          ? 5
          : account.accountId === server.accountIds.applicant
            ? 3
            : 1;
    account.quotaSummary = summary(epoch);
  }
}

async function setup(page, { policyOverrides } = {}) {
  const server = await mockAdminApi(page);
  server.signInAs("ADMIN");
  seedSummaries(server);
  const writes = [];
  let currentPolicy = { ...policy, ...policyOverrides };
  await page.route("**/admin/llm-quota-*", (route) => {
    const req = route.request();
    if (req.method() === "GET") return route.fulfill({ json: currentPolicy });
    const body = req.postDataJSON();
    writes.push({ key: req.headers()["idempotency-key"], body });
    if (req.method() === "PUT") {
      const nextPolicy = {
        ...currentPolicy,
        revision: currentPolicy.revision + 1,
        globalResetEpoch: currentPolicy.globalResetEpoch + 1,
        updatedBy: { accountId: ADMIN_ID, displayName: "示例管理员" },
        source: "ADMIN",
      };
      currentPolicy = nextPolicy;
      return route.fulfill({
        json: {
          policy: nextPolicy,
          globalResetEpoch: nextPolicy.globalResetEpoch,
          effectiveAt: policy.updatedAt,
        },
      });
    }
    return route.fulfill({
      json: {
        resetId: "92000000-0000-4000-8000-000000000001",
        scope: body.scope,
        affectedAccounts: body.scope === "SELECTED" ? body.selectedAccounts.length : 24,
        globalResetEpoch:
          body.scope === "ALL"
            ? currentPolicy.globalResetEpoch + 1
            : currentPolicy.globalResetEpoch,
        ...(body.scope === "SELECTED"
          ? {
              accountResetEpochs: Object.fromEntries(
                body.selectedAccounts.map((item) => [
                  item.accountId,
                  item.expectedAccountResetEpoch + 1,
                ]),
              ),
            }
          : {}),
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
const rowFor = (page, email) => page.locator("tbody tr").filter({ hasText: email });
const checkboxIn = (row) => row.locator('input[type="checkbox"]');

test("仅重置所选账号，提交 D7 冻结基线与账号代次", async ({ page }) => {
  const { server, writes } = await setup(page);
  const student = server.state.accounts.find(
    (item) => item.accountId === server.accountIds.student,
  );
  const teacher = server.state.accounts.find(
    (item) => item.accountId === server.accountIds.teacher,
  );
  await capture(page, "accounts");
  await checkboxIn(rowFor(page, student.email)).check();
  await checkboxIn(rowFor(page, teacher.email)).check();
  await expect(page.locator(".budget-toolbar")).toContainText("已选 2 人");
  await expect(page.locator(".budget-toolbar")).toContainText("策略版本 7 · 全局重置代次 3");
  await button(page, "重置所选额度").click();
  await expect(page.getByRole("dialog")).toContainText("选择基线：策略版本 7 · 全局重置代次 3");
  await page.getByLabel("操作原因").fill("恢复学习额度");
  await button(page, "下一步").click();
  await expect(page.getByRole("dialog")).toContainText("选择基线：策略版本 7 · 全局重置代次 3");
  await expect(page.getByRole("dialog")).toContainText("账号代次");
  await capture(page, "selected");
  await button(page, "确认重置").click();
  await expect(page.getByText(/已重置 2 个账号/)).toBeVisible();
  expect(writes[0].key).toBeTruthy();
  const expectedAccounts = [
    { accountId: server.accountIds.student, expectedAccountResetEpoch: 2 },
    { accountId: server.accountIds.teacher, expectedAccountResetEpoch: 5 },
  ].sort((left, right) => left.accountId.localeCompare(right.accountId));
  expect(writes[0].body).toEqual({
    scope: "SELECTED",
    selectedAccounts: expectedAccounts,
    expectedPolicyRevision: 7,
    expectedGlobalResetEpoch: 3,
    reason: "恢复学习额度",
  });
  expect(writes[0].body.accountIds).toBeUndefined();
});

test("部分重置冲突整批未生效，刷新后重新确认并使用新键", async ({ page }) => {
  const { server, writes } = await setup(page);
  const student = server.state.accounts.find(
    (item) => item.accountId === server.accountIds.student,
  );
  await checkboxIn(rowFor(page, student.email)).check();
  await button(page, "下一页").click();
  await expect(page.locator("tbody tr")).toHaveCount(5);
  const secondRow = page
    .locator("tbody tr")
    .filter({ has: page.locator('input[type="checkbox"]:enabled') })
    .first();
  const selectedEmail = (await secondRow.locator('td[data-field="账号"] small').innerText()).trim();
  const selectedAccount = server.state.accounts.find((item) => item.email === selectedEmail);
  const initialEpoch = selectedAccount.quotaSummary.accountResetEpoch;
  await checkboxIn(secondRow).check();
  await expect(page.locator(".budget-toolbar")).toContainText("已选 2 人");

  let firstAttempt = true;
  await page.route("**/admin/llm-quota-resets", (route) => {
    const req = route.request();
    const body = req.postDataJSON();
    writes.push({ key: req.headers()["idempotency-key"], body });
    if (firstAttempt) {
      firstAttempt = false;
      selectedAccount.quotaSummary = {
        ...selectedAccount.quotaSummary,
        quotaState: "FIVE_HOUR_EXHAUSTED",
        accountResetEpoch: selectedAccount.quotaSummary.accountResetEpoch + 1,
        fiveHour: windowView({
          limit: 10,
          settledCost: 9,
          reservedCost: 1,
          remainingCost: 0,
          quotaWindowState: "EXHAUSTED",
        }),
      };
      return route.fulfill({
        status: 409,
        json: { code: "ACCOUNT_SELECTION_STALE", message: "stale" },
      });
    }
    return route.fulfill({
      json: {
        resetId: "92000000-0000-4000-8000-000000000002",
        scope: "SELECTED",
        affectedAccounts: body.selectedAccounts.length,
        globalResetEpoch: 3,
        accountResetEpochs: Object.fromEntries(
          body.selectedAccounts.map((item) => [item.accountId, item.expectedAccountResetEpoch + 1]),
        ),
        effectiveAt: policy.updatedAt,
      },
    });
  });

  await button(page, "重置所选额度").click();
  await page.getByLabel("操作原因").fill("核对选择");
  await button(page, "下一步").click();
  await button(page, "确认重置").click();
  await expect(page.locator("dialog [role=alert]")).toContainText("整批未生效");
  await expect(page.locator("dialog [role=alert]")).toContainText("所选账号或额度代次已变化");
  await capture(page, "stale");
  expect(writes).toHaveLength(1);

  await button(page, "刷新后重新核对").click();
  await expect(page.getByRole("dialog")).toHaveCount(0);
  await expect(button(page, "重置所选额度")).toBeDisabled();
  const refreshedRow = rowFor(page, selectedEmail);
  await expect(refreshedRow.locator('td[data-field="额度状态"]')).toContainText("5 小时已用完");
  await expect(refreshedRow.locator('td[data-field="5 小时"]')).toContainText("剩余 0.00");
  await expect(refreshedRow.locator('td[data-field="5 小时"]')).toContainText("已耗尽");

  await checkboxIn(refreshedRow).check();
  await button(page, "上一页").click();
  await expect(page.locator("tbody tr")).toHaveCount(20);
  await checkboxIn(rowFor(page, student.email)).check();
  await expect(page.locator(".budget-toolbar")).toContainText("已选 2 人");
  await button(page, "重置所选额度").click();
  await page.getByLabel("操作原因").fill("核对选择");
  await button(page, "下一步").click();
  await expect(page.getByRole("dialog")).toContainText("选择基线：策略版本 7 · 全局重置代次 3");
  await button(page, "确认重置").click();
  await expect(page.getByText(/已重置 2 个账号/)).toBeVisible();
  expect(writes).toHaveLength(2);
  expect(writes[1].key).not.toBe(writes[0].key);
  const staleAccount = writes[0].body.selectedAccounts.find(
    (item) => item.accountId === selectedAccount.accountId,
  );
  const refreshedAccount = writes[1].body.selectedAccounts.find(
    (item) => item.accountId === selectedAccount.accountId,
  );
  expect(staleAccount.expectedAccountResetEpoch).toBe(initialEpoch);
  expect(refreshedAccount.expectedAccountResetEpoch).toBe(
    staleAccount.expectedAccountResetEpoch + 1,
  );
  expect(writes[1].body.expectedPolicyRevision).toBe(7);
  expect(writes[1].body.expectedGlobalResetEpoch).toBe(3);
});

test("跨页勾选核对同一全局基线，后台变化不静默替换旧选择", async ({ page }) => {
  const { server } = await setup(page);
  const student = server.state.accounts.find(
    (item) => item.accountId === server.accountIds.student,
  );
  await checkboxIn(rowFor(page, student.email)).check();
  await expect(page.locator(".budget-toolbar")).toContainText("策略版本 7 · 全局重置代次 3");
  for (const account of server.state.accounts) {
    if (account.role === "ADMIN") continue;
    account.quotaSummary = {
      ...account.quotaSummary,
      policyRevision: 8,
      globalResetEpoch: 4,
      accountResetEpoch: account.quotaSummary.accountResetEpoch + 1,
    };
  }
  await button(page, "下一页").click();
  await expect(page.locator("tbody tr")).toHaveCount(5);
  const nextBox = page.locator("tbody input:enabled").first();
  await nextBox.click();
  await expect(page.getByRole("alert").filter({ hasText: "额度基线已变化" })).toBeVisible();
  await expect(nextBox).not.toBeChecked();
  await expect(page.locator(".budget-toolbar")).toContainText("已选 1 人");
  await expect(page.locator(".budget-toolbar")).toContainText("策略版本 7 · 全局重置代次 3");

  await button(page, "刷新").click();
  await expect(button(page, "重置所选额度")).toBeDisabled();
  await expect(page.locator("tbody td[data-field='额度状态']").first()).toContainText("策略 8");
  await page.locator("tbody input:enabled").first().check();
  await expect(page.locator(".budget-toolbar")).toContainText("策略版本 8 · 全局重置代次 4");
  await button(page, "重置所选额度").click();
  await expect(page.getByRole("dialog")).toContainText("选择基线：策略版本 8 · 全局重置代次 4");
});

test("成功响应丢失后以原幂等键和原负载重试取回原回执", async ({ page }) => {
  const { server } = await setup(page);
  const student = server.state.accounts.find(
    (item) => item.accountId === server.accountIds.student,
  );
  await checkboxIn(rowFor(page, student.email)).check();
  const attempts = [];
  await page.route("**/admin/llm-quota-resets", (route) => {
    const req = route.request();
    attempts.push({ key: req.headers()["idempotency-key"], body: req.postDataJSON() });
    if (attempts.length === 1) return route.abort();
    return route.fulfill({
      json: {
        resetId: "92000000-0000-4000-8000-000000000003",
        scope: "SELECTED",
        affectedAccounts: 1,
        globalResetEpoch: 3,
        accountResetEpochs: { [server.accountIds.student]: 3 },
        effectiveAt: policy.updatedAt,
      },
    });
  });
  await button(page, "重置所选额度").click();
  await page.getByLabel("操作原因").fill("网络中断重试");
  await button(page, "下一步").click();
  await button(page, "确认重置").click();
  await expect(page.locator("dialog [role=alert]")).toContainText("保持内容不变");
  expect(attempts).toHaveLength(1);
  await expect(button(page, "确认重置")).toBeEnabled();
  await button(page, "确认重置").click();
  await expect(page.getByText(/已重置 1 个账号/)).toBeVisible();
  expect(attempts).toHaveLength(2);
  expect(attempts[1].key).toBe(attempts[0].key);
  expect(attempts[1].body).toEqual(attempts[0].body);
  expect(attempts[0].body.selectedAccounts).toEqual([
    { accountId: server.accountIds.student, expectedAccountResetEpoch: 2 },
  ]);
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

test("策略二次确认、空 updatedBy 可读及个人用量详情", async ({ page }) => {
  const { server, writes } = await setup(page, {
    policyOverrides: { source: "BOOTSTRAP_ENV", updatedBy: null },
  });
  await button(page, "额度策略").click();
  await expect(page.getByRole("dialog")).toContainText("系统初始化");
  await expect(page.getByRole("dialog")).toContainText("计价版本 standard");
  await expect(page.getByRole("dialog")).toContainText("单位 额度点");
  await expect(page.locator('[name="pricingVersion"]')).toHaveCount(0);
  await page.getByLabel("5 小时额度").fill("12");
  await page.getByLabel("操作原因").fill("调整学生额度");
  await capture(page, "policy");
  await button(page, "下一步").click();
  await expect(page.getByRole("dialog")).toContainText("新额度：5 小时 12.00，7 天 80.00");
  await expect(page.getByRole("dialog").getByText(/重置全部账号额度.*不可撤销/)).toBeVisible();
  expect(writes).toHaveLength(0);
  await button(page, "确认更新并重置").click();
  await expect(page.getByText(/已更新策略并重置/)).toBeVisible();
  await expect(page.getByRole("status").filter({ hasText: "策略版本 8" })).toContainText(
    "全局重置代次 4",
  );
  await expect(page.getByRole("status").filter({ hasText: "策略版本 8" })).toContainText(
    "北京时间",
  );
  expect(writes[0].body).toEqual({
    fiveHourCostLimit: 12,
    sevenDayCostLimit: 80,
    expectedRevision: 7,
    reason: "调整学生额度",
  });
  const accountId = server.accountIds.student;
  await page.route("**/accounts/*/llm-quota", (route) =>
    route.fulfill({
      json: {
        accountId,
        quotaMode: "STUDENT_OR_TEACHER",
        policyRevision: 8,
        globalResetEpoch: 4,
        accountResetEpoch: 3,
        rowVersion: 4,
        fiveHour: summary(3).fiveHour,
        sevenDay: summary(3).sevenDay,
        rawUsage: {
          attempts: 3,
          unknownUsageAttempts: 1,
          totalTokens: 550,
          inputTokens: null,
          outputTokens: null,
          imageInputs: null,
          embeddingTokens: null,
          rerankQueries: null,
          rerankDocuments: null,
        },
        debtCost: 0,
        lastConsumedAt: "2026-12-19T01:30:00Z",
        usageByStage: [
          { stage: "QA_GENERATION", attempts: 2, settledCost: 1, rawUsage: { attempts: 2 } },
          { stage: "NEW_STAGE", attempts: 1, settledCost: 0, rawUsage: { attempts: 1 } },
        ],
        usageByModel: [],
        recentResets: [],
      },
    }),
  );
  await page.goto(`/accounts/${accountId}`);
  await expect(page.getByText("550")).toBeVisible();
  await expect(page.locator(".budget-detail")).toContainText("回答生成 · 2 次");
  await expect(page.locator(".budget-detail")).toContainText("其他调用 · 1 次");
  await expect(page.locator(".budget-detail")).not.toContainText(/QA_GENERATION|NEW_STAGE/);
  await expect(page.locator(".budget-detail")).toContainText("策略版本 8");
  await expect(page.locator(".budget-detail")).toContainText("全局代次 4");
  await expect(page.locator(".budget-detail")).toContainText("账号代次 3");
  await expect(page.locator(".budget-detail")).toContainText("最近使用 2026/12/19 09:30");
  await page.locator(".budget-detail").scrollIntoViewIfNeeded();
  await capture(page, "detail");
});

test("列表摘要与详情同口径展示已结算、剩余、在途、暂占与耗尽", async ({ page }) => {
  const { server } = await setup(page);
  const teacher = server.state.accounts.find(
    (item) => item.accountId === server.accountIds.teacher,
  );
  const fiveHour = windowView({
    limit: 10,
    settledCost: 4,
    reservedCost: 6,
    remainingCost: 0,
    quotaWindowState: "ACTIVE",
  });
  const sevenDay = windowView({
    limit: 80,
    settledCost: 80,
    reservedCost: 0,
    remainingCost: 0,
    windowEndsAt: "2026-12-26T01:00:00Z",
    quotaWindowState: "EXHAUSTED",
  });
  teacher.quotaSummary = {
    ...teacher.quotaSummary,
    quotaState: "FIVE_HOUR_EXHAUSTED",
    fiveHour,
    sevenDay,
  };
  await page.reload();
  const row = rowFor(page, teacher.email);
  const shortCell = row.locator('td[data-field="5 小时"]');
  const weekCell = row.locator('td[data-field="7 天"]');
  const stateCell = row.locator('td[data-field="额度状态"]');
  await expect(shortCell).toContainText("已结算 4.00");
  await expect(shortCell).toContainText("剩余 0.00");
  await expect(shortCell).toContainText("在途 6.00");
  await expect(shortCell).toContainText("额度暂被占用");
  await expect(weekCell).toContainText("已结算 80.00");
  await expect(weekCell).toContainText("剩余 0.00");
  await expect(weekCell).toContainText("已耗尽");
  await expect(stateCell).toContainText("5 小时已用完");
  await expect(stateCell).toContainText("策略 7 · 全局 3 · 账号 5");

  await page.route("**/accounts/*/llm-quota", (route) =>
    route.fulfill({
      json: {
        accountId: teacher.accountId,
        quotaMode: "STUDENT_OR_TEACHER",
        policyRevision: 7,
        globalResetEpoch: 3,
        accountResetEpoch: 5,
        rowVersion: 2,
        fiveHour,
        sevenDay,
        rawUsage: {
          attempts: 2,
          unknownUsageAttempts: 0,
          totalTokens: 120,
          inputTokens: 100,
          outputTokens: 20,
          imageInputs: 0,
          embeddingTokens: 0,
          rerankQueries: 0,
          rerankDocuments: 0,
        },
        debtCost: 0,
        lastConsumedAt: null,
        usageByStage: [],
        usageByModel: [],
        recentResets: [],
      },
    }),
  );
  await row.getByRole("link", { name: "详情" }).click();
  const detail = page.locator(".budget-detail");
  await expect(detail).toContainText("策略版本 7");
  await expect(detail).toContainText("全局代次 3");
  await expect(detail).toContainText("账号代次 5");
  const shortWindow = detail.getByRole("article", { name: "5 小时滚动额度" });
  const weekWindow = detail.getByRole("article", { name: "7 天滚动额度" });
  await expect(shortWindow.getByRole("progressbar")).toHaveAttribute("value", "0.4");
  await expect(shortWindow).toContainText("已用 4.00 credits");
  await expect(shortWindow).toContainText("在途6.00 credits");
  await expect(shortWindow).toContainText("当前可用0.00 credits");
  await expect(shortWindow).toContainText("额度暂被占用");
  await expect(weekWindow.getByRole("progressbar")).toHaveAttribute("value", "1");
  await expect(weekWindow).toContainText("已用 80.00 credits");
  await expect(weekWindow).toContainText("已用完");
  await expect(detail).toContainText("最近使用 —");
});

test("暂无调用时显示确定的零次数，未计量的 Token 仍显示未知", async ({ page }) => {
  const { server } = await setup(page);
  const accountId = server.accountIds.student;
  await page.route("**/accounts/*/llm-quota", (route) =>
    route.fulfill({
      json: {
        accountId,
        quotaMode: "STUDENT_OR_TEACHER",
        policyRevision: 7,
        globalResetEpoch: 3,
        accountResetEpoch: 1,
        rowVersion: 3,
        fiveHour: { ...unstartedWindow, limit: 10 },
        sevenDay: { ...unstartedWindow, limit: 80, remainingCost: 80 },
        lastConsumedAt: null,
        rawUsage: {
          attempts: 0,
          unknownUsageAttempts: 0,
          totalTokens: null,
          inputTokens: null,
          outputTokens: null,
          imageInputs: null,
          embeddingTokens: null,
          rerankQueries: null,
          rerankDocuments: null,
        },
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
  await expect(detail).toContainText("最近使用 —");
  await detail.scrollIntoViewIfNeeded();
  await capture(page, "zero-counts");
});

test("额度筛选与排序发送真实查询条件，跨页保留选择且筛选后清除原选择", async ({ page }) => {
  const { server } = await setup(page);
  const firstEmail = server.state.accounts.find(
    (account) => account.accountId === server.accountIds.student,
  ).email;
  await expect(
    page.locator('td[data-field="最近使用"]').filter({ hasText: "2026/12/19 09:30" }).first(),
  ).toBeVisible();
  await checkboxIn(rowFor(page, firstEmail)).check();
  await button(page, "下一页").click();
  await expect(page.locator("tbody tr")).toHaveCount(5);
  await expect(page.locator(".budget-toolbar")).toContainText("已选 1 人");
  await expect(button(page, "重置所选额度")).toBeEnabled();
  await page.locator("tbody input:enabled").first().check();
  await expect(page.locator(".budget-toolbar")).toContainText("已选 2 人");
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
  const row = rowFor(page, student.email);
  const recent = row.locator('td[data-field="最近使用"]');
  await expect(recent).toHaveText("2026/12/19 09:30");
  student.quotaSummary = null;
  await page.reload();
  await expect(row.locator('td[data-field="额度状态"]')).toHaveText("未知");
  await expect(recent).toHaveText("—");
  await expect(checkboxIn(row)).toBeDisabled();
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

test("管理端个人页和管理员账号详情按目标账号展示不限额用量", async ({ page }) => {
  const { server } = await setup(page);
  const usage = {
    observedAt: "2026-12-24T10:00:00Z",
    fiveHour: { knownCost: 0, callCount: 0, missingCostCount: 0 },
    sevenDay: { knownCost: 5.75, callCount: 4, missingCostCount: 0 },
  };
  await page.route("**/account/llm-quota", (route) =>
    route.fulfill({
      json: {
        accountId: server.accountIds.admin,
        quotaMode: "ADMIN_EXEMPT",
        costUnit: "CREDIT",
        ...usage,
      },
    }),
  );
  await page.goto("/account");
  const personal = page.locator("#model-quota");
  await expect(personal.getByRole("img", { name: "不限额" })).toHaveCount(1);
  await expect(personal).toContainText("5.75 credits");
  await page.route("**/accounts/*/llm-quota", (route) =>
    route.fulfill({
      json: {
        accountId: server.accountIds.admin,
        ...exemptSummary(),
        exemptUsage: usage,
        rowVersion: 0,
        rawUsage: { attempts: 0 },
        usageByStage: [],
        usageByModel: [],
        recentResets: [],
        debtCost: 0,
      },
    }),
  );
  await page.goto("/accounts/" + server.accountIds.admin);
  const detail = page.locator(".budget-detail");
  await expect(detail.getByRole("img", { name: "不限额" })).toHaveCount(1);
  await expect(detail).toContainText("5.75 credits");
  await expect(detail).not.toContainText(/剩余|重置|%/);
});
