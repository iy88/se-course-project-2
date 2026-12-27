import { expect, test } from "@playwright/test";
import { accounts, createAccountDouble, exemptQuota } from "./support/fake-account-api.mjs";
import { createDiscoveryDouble, pagedKeyword } from "./support/fake-discovery-api.mjs";
import { signOut } from "./support/session.mjs";

const studentId = accounts["student@example.test"].identity.accountId;
const teacherId = accounts["teacher@example.test"].identity.accountId;
const pendingId = accounts["pending@example.test"].identity.accountId;

function windowView(overrides) {
  return {
    limit: 10,
    settledCost: 0,
    remainingCost: 10,
    windowStartedAt: null,
    windowEndsAt: null,
    quotaWindowState: "UNSTARTED",
    ...overrides,
  };
}

function quotaView(accountId, sevenDay, fiveHour) {
  return {
    accountId,
    quotaMode: "STUDENT_OR_TEACHER",
    costUnit: "CREDIT",
    sevenDay,
    fiveHour,
  };
}

function windowCard(page, label) {
  return page
    .locator(".quota-window")
    .filter({ has: page.getByRole("heading", { name: label, exact: true }) });
}

test("shows independent rolling windows, exhausted state, Shanghai reset time, and refresh", async ({
  page,
}) => {
  const server = createAccountDouble();
  server.signInAs("student@example.test");
  await server.attach(page);
  let version = 1;
  const requests = [];
  await page.route("**/api/v1/account/llm-quota", (route) => {
    const request = route.request();
    requests.push(new URL(request.url()));
    expect(request.method()).toBe("GET");
    expect(new URL(request.url()).search).toBe("");
    const sevenDay =
      version === 1
        ? windowView({
            limit: 10,
            settledCost: 10,
            remainingCost: 0,
            windowStartedAt: "2026-12-10T01:00:00Z",
            windowEndsAt: "2026-12-17T01:00:00Z",
            quotaWindowState: "EXHAUSTED",
          })
        : windowView({
            limit: 10,
            settledCost: 4,
            remainingCost: 5,
            windowStartedAt: "2026-12-17T01:00:00Z",
            windowEndsAt: "2026-12-24T01:00:00Z",
            quotaWindowState: "ACTIVE",
          });
    const fiveHour = windowView({
      limit: 5,
      settledCost: 4,
      remainingCost: 0,
      windowStartedAt: "2026-12-11T01:00:00Z",
      windowEndsAt: "2026-12-11T06:00:00Z",
      quotaWindowState: "ACTIVE",
    });
    return route.fulfill({ json: quotaView(studentId, sevenDay, fiveHour) });
  });

  await page.goto("/account");
  await expect(page.getByRole("heading", { name: "模型调用额度" })).toBeVisible();
  const sevenDay = windowCard(page, "7 天滚动额度");
  const fiveHour = windowCard(page, "5 小时滚动额度");
  await expect(sevenDay.getByText("已用完", { exact: true })).toBeVisible();
  await expect(sevenDay.locator(".quota-available strong")).toHaveText("0.00 credits");
  await expect(sevenDay.getByRole("progressbar")).toHaveAttribute("value", "1");
  await expect(sevenDay.locator(".quota-used")).toHaveText("已用 10.00 credits（100%）");
  await expect(sevenDay).not.toContainText("在途占用");
  await expect(sevenDay).toContainText("额度上限");
  await expect(sevenDay).toContainText("10.00 credits");
  await expect(sevenDay.locator("time")).toHaveAttribute("datetime", "2026-12-17T01:00:00.000Z");
  await expect(sevenDay.locator("time")).toHaveText("2026年12月17日 09:00");
  await expect(sevenDay).toContainText("北京时间");

  await expect(fiveHour.getByText("暂被占用", { exact: true })).toBeVisible();
  await expect(fiveHour.locator(".quota-available strong")).toHaveText("0.00 credits");
  await expect(fiveHour).toContainText("5.00 credits");
  await expect(
    fiveHour.getByRole("progressbar", { name: "5 小时滚动额度已用比例" }),
  ).toHaveAttribute("value", "0.8");
  await expect(fiveHour.locator(".quota-used")).toHaveText("已用 4.00 credits（80%）");
  await expect(fiveHour).toContainText("额度暂被占用，稍后重试。");
  await expect(fiveHour.locator("time")).toHaveCount(0);
  expect(requests).toHaveLength(1);

  version = 2;
  await page.getByRole("button", { name: "刷新", exact: true }).click();
  await expect(sevenDay.getByText("使用中", { exact: true })).toBeVisible();
  await expect(sevenDay.locator(".quota-available strong")).toHaveText("5.00 credits");
  await expect(sevenDay.getByRole("progressbar")).toHaveAttribute("value", "0.4");
  await expect(sevenDay.locator(".quota-used")).toHaveText("已用 4.00 credits（40%）");
  await expect(sevenDay.locator("time")).toHaveText("2026年12月24日 09:00");
  expect(requests).toHaveLength(2);
});

test("shows precise usage at the right of each meter without overflowing on mobile", async ({
  page,
}) => {
  const server = createAccountDouble();
  server.signInAs("student@example.test");
  await server.attach(page);
  const active = {
    quotaWindowState: "ACTIVE",
    windowStartedAt: "2026-12-11T01:00:00Z",
    windowEndsAt: "2026-12-11T06:00:00Z",
  };
  await page.route("**/api/v1/account/llm-quota", (route) =>
    route.fulfill({
      json: quotaView(
        studentId,
        windowView({
          ...active,
          limit: 20000,
          settledCost: 18455.079015625,
          remainingCost: 1544.920984375,
          windowEndsAt: "2026-12-18T01:00:00Z",
        }),
        windowView({ ...active, limit: 1250, settledCost: 62.5, remainingCost: 1187.5 }),
      ),
    }),
  );
  await page.goto("/account");
  const weekly = windowCard(page, "7 天滚动额度");
  await expect(weekly.locator(".quota-used")).toHaveText("已用 18,455.08 credits（92.28%）");
  await expect(weekly.getByRole("progressbar")).toHaveAttribute(
    "aria-valuetext",
    "已用 18,455.08 credits（92.28%）",
  );
  await expect(windowCard(page, "5 小时滚动额度").getByRole("progressbar")).toHaveAttribute(
    "value",
    "0.05",
  );
  for (const width of [1280, 320]) {
    await page.setViewportSize({ width, height: 900 });
    const amount = await weekly.locator(".quota-used").boundingBox();
    const bar = await weekly.getByRole("progressbar").boundingBox();
    expect(amount.x + amount.width).toBeCloseTo(bar.x + bar.width, 0);
    expect(await weekly.evaluate((el) => el.scrollWidth <= el.clientWidth)).toBe(true);
  }
});

test("shows loading, unstarted windows without reset timestamps, and unknown instead of zero", async ({
  page,
}) => {
  const server = createAccountDouble();
  server.signInAs("teacher@example.test");
  await server.attach(page);
  let release;
  const gate = new Promise((resolve) => {
    release = resolve;
  });
  await page.route("**/api/v1/account/llm-quota", async (route) => {
    await gate;
    const unknownSevenDay = windowView({
      limit: 10,
      settledCost: null,
      remainingCost: null,
    });
    const unstartedFiveHour = windowView({ limit: 5, remainingCost: 5 });
    return route.fulfill({ json: quotaView(teacherId, unknownSevenDay, unstartedFiveHour) });
  });

  await page.goto("/account");
  await expect(page.getByText("正在加载模型调用额度…")).toBeVisible();
  release();
  const sevenDay = windowCard(page, "7 天滚动额度");
  const fiveHour = windowCard(page, "5 小时滚动额度");
  await expect(sevenDay.getByText("尚未开始", { exact: true })).toBeVisible();
  await expect(sevenDay.locator(".quota-available strong")).toHaveText("未知");
  await expect(sevenDay.locator(".quota-used")).toHaveText("已用 未知");
  await expect(sevenDay.getByRole("progressbar")).toHaveCount(0);
  await expect(fiveHour.getByRole("progressbar")).toHaveAttribute("value", "0");
  await expect(sevenDay.locator(".quota-available")).not.toContainText("0.00 credits");
  await expect(sevenDay).toContainText("10.00 credits");
  await expect(fiveHour.getByText("尚未开始", { exact: true })).toBeVisible();
  for (const card of [fiveHour, sevenDay]) {
    await expect(card).toContainText("首次获得模型调用授权时开始计时");
    await expect(card).toContainText("下次获得授权时重新计时");
  }
  await expect(fiveHour.locator(".quota-available strong")).toHaveText("5.00 credits");
  await expect(sevenDay.locator("time")).toHaveCount(0);
  await expect(fiveHour.locator("time")).toHaveCount(0);
  await expect(page.getByText("重置时间")).toHaveCount(0);
  if (process.env.QUOTA_SCREEN_DIR)
    await page.locator(".quota-window-grid").screenshot({
      path: `${process.env.QUOTA_SCREEN_DIR}/unstarted.png`,
    });
});

test("shows a retryable error instead of zero when quota loading fails", async ({ page }) => {
  const server = createAccountDouble();
  server.signInAs("student@example.test");
  await server.attach(page);
  let attempts = 0;
  await page.route("**/api/v1/account/llm-quota", (route) => {
    attempts += 1;
    if (attempts === 1) {
      return route.fulfill({
        status: 503,
        json: { code: "DEPENDENCY_UNAVAILABLE", message: "Service unavailable" },
      });
    }
    return route.fulfill({
      json: quotaView(
        studentId,
        windowView({
          limit: 10,
          remainingCost: 8,
          settledCost: 2,
          quotaWindowState: "ACTIVE",
          windowStartedAt: "2026-12-11T01:00:00Z",
          windowEndsAt: "2026-12-18T01:00:00Z",
        }),
        windowView({
          limit: 5,
          remainingCost: 1,
          settledCost: 4,
          quotaWindowState: "ACTIVE",
          windowStartedAt: "2026-12-11T01:00:00Z",
          windowEndsAt: "2026-12-11T06:00:00Z",
        }),
      ),
    });
  });

  await page.goto("/account");
  const alert = page.getByRole("alert");
  await expect(alert).toContainText("模型调用额度暂不可用，请稍后重试。");
  await expect(page.locator(".quota-available")).toHaveCount(0);
  await page.getByRole("button", { name: "重试" }).click();
  await expect(windowCard(page, "7 天滚动额度").locator(".quota-available strong")).toHaveText(
    "8.00 credits",
  );
  await expect(windowCard(page, "5 小时滚动额度").locator(".quota-available strong")).toHaveText(
    "1.00 credits",
  );
  expect(attempts).toBe(2);
});

test("shows the quota panel for pending teachers", async ({ page }) => {
  const server = createAccountDouble();
  server.signInAs("pending@example.test");
  await server.attach(page);
  const requests = [];
  await page.route("**/api/v1/account/llm-quota", (route) => {
    requests.push(route.request().url());
    return route.fulfill({
      json: quotaView(
        pendingId,
        windowView({ limit: 6250, remainingCost: 6250 }),
        windowView({ limit: 1250, remainingCost: 1250 }),
      ),
    });
  });
  await page.goto("/account");
  await expect(page.getByRole("heading", { name: "模型调用额度" })).toBeVisible();
  await expect(windowCard(page, "7 天滚动额度").locator(".quota-available strong")).toHaveText(
    "6,250.00 credits",
  );
  await expect(windowCard(page, "5 小时滚动额度").locator(".quota-available strong")).toHaveText(
    "1,250.00 credits",
  );
  expect(requests).toHaveLength(1);
});

test("refetches quota when the window regains focus", async ({ page }) => {
  const server = createAccountDouble();
  server.signInAs("student@example.test");
  await server.attach(page);
  let reads = 0;
  await page.route("**/api/v1/account/llm-quota", (route) => {
    reads += 1;
    const remaining = reads === 1 ? 8 : 7;
    return route.fulfill({
      json: quotaView(
        studentId,
        windowView({
          limit: 10,
          remainingCost: remaining,
          settledCost: 10 - remaining,
          quotaWindowState: "ACTIVE",
          windowStartedAt: "2026-12-11T01:00:00Z",
          windowEndsAt: "2026-12-18T01:00:00Z",
        }),
        windowView({ limit: 5, remainingCost: 5, quotaWindowState: "UNSTARTED" }),
      ),
    });
  });
  await page.goto("/account");
  await expect(windowCard(page, "7 天滚动额度").locator(".quota-available strong")).toHaveText(
    "8.00 credits",
  );
  await page.evaluate(() => {
    window.dispatchEvent(new Event("visibilitychange"));
  });
  await expect.poll(() => reads).toBe(2);
  await expect(windowCard(page, "7 天滚动额度").locator(".quota-available strong")).toHaveText(
    "7.00 credits",
  );
});

test("管理员个人额度区分零用量、部分缺失和全部未知，拒绝其他账号数据", async ({ page }) => {
  const server = createAccountDouble();
  server.signInAs("admin@example.test");
  await server.attach(page);
  await page.goto("/account");
  const panel = page.locator("#model-quota");
  await expect(panel.getByRole("img", { name: "不限额" })).toHaveCount(1);
  await expect(panel.getByRole("article", { name: "近 5 小时" })).toContainText("0.00 credits");
  await expect(panel.getByRole("article", { name: "近 7 天" })).toContainText("7.25 credits");
  await expect(panel).toContainText("1 次调用缺少成本");
  await expect(panel).not.toContainText(/剩余|重置|%/);
  const response = exemptQuota(accounts["admin@example.test"].identity.accountId);
  response.fiveHour = { knownCost: 0, callCount: 2, missingCostCount: 2 };
  await page.route("**/api/v1/account/llm-quota", (route) => route.fulfill({ json: response }));
  await panel.getByRole("button", { name: "刷新" }).click();
  await expect(panel).toContainText("用量未知");
  await expect(panel).not.toContainText("0.00 credits");
  response.accountId = studentId;
  await panel.getByRole("button", { name: "刷新" }).click();
  await expect(panel.getByRole("alert")).toBeVisible();
  await expect(panel.getByRole("article")).toHaveCount(0);
});

test("refetches quota for another signed-in account without showing the previous account values", async ({
  page,
}) => {
  const server = createAccountDouble();
  server.signInAs("student@example.test");
  await server.attach(page);
  const requestedAccounts = [];
  await page.route("**/api/v1/account/llm-quota", (route) => {
    const email = server.state.signedInEmail;
    requestedAccounts.push(email);
    if (email === "student@example.test") {
      return route.fulfill({
        json: quotaView(
          studentId,
          windowView({
            limit: 10,
            remainingCost: 8,
            settledCost: 2,
            quotaWindowState: "ACTIVE",
            windowStartedAt: "2026-12-11T01:00:00Z",
            windowEndsAt: "2026-12-18T01:00:00Z",
          }),
          windowView({
            limit: 5,
            remainingCost: 1,
            settledCost: 4,
            quotaWindowState: "ACTIVE",
            windowStartedAt: "2026-12-11T01:00:00Z",
            windowEndsAt: "2026-12-11T06:00:00Z",
          }),
        ),
      });
    }
    if (email === "teacher@example.test") {
      return route.fulfill({
        json: quotaView(
          teacherId,
          windowView({
            limit: 10,
            remainingCost: 3,
            settledCost: 7,
            quotaWindowState: "ACTIVE",
            windowStartedAt: "2026-12-11T01:00:00Z",
            windowEndsAt: "2026-12-18T01:00:00Z",
          }),
          windowView({ limit: 5, remainingCost: 5, quotaWindowState: "UNSTARTED" }),
        ),
      });
    }
    return route.fulfill({
      status: 401,
      json: { code: "AUTHENTICATION_REQUIRED", message: "需要登录。" },
    });
  });

  await page.goto("/account");
  await expect(windowCard(page, "7 天滚动额度").locator(".quota-available strong")).toHaveText(
    "8.00 credits",
  );
  await signOut(page, "示例学生");
  await page.goto("/login");
  await page.getByLabel("邮箱").fill("teacher@example.test");
  await page.getByLabel("密码").fill("mock-pass-1234");
  await page.getByRole("button", { name: "登录", exact: true }).click();
  await expect(page.getByRole("heading", { name: "学习空间", level: 1 })).toBeVisible();
  await page.goto("/account");
  await expect(windowCard(page, "7 天滚动额度").locator(".quota-available strong")).toHaveText(
    "3.00 credits",
  );
  await expect(page.getByText("8.00 credits")).toHaveCount(0);
  expect(requestedAccounts).toEqual(["student@example.test", "teacher@example.test"]);
});

test("links expired search quota errors to the current account quota panel", async ({ page }) => {
  const account = createAccountDouble();
  account.signInAs("student@example.test");
  await account.attach(page);
  await createDiscoveryDouble().attach(page);
  await page.route("**/api/v1/courses?**", (route) =>
    route.fulfill({
      status: 429,
      headers: { "retry-after": "60" },
      json: {
        code: "MODEL_BUDGET_EXCEEDED",
        message: "模型调用额度已用完，请稍后重试。",
      },
    }),
  );

  await page.goto(`/courses?keyword=${encodeURIComponent(pagedKeyword)}`);
  const alert = page.getByRole("alert");
  await expect(alert).toContainText("模型调用额度已用完，请稍后重试或联系管理员。");
  const link = alert.getByRole("link", { name: "查看我的额度" });
  await expect(link).toBeVisible();
  await link.click();
  await expect(page).toHaveURL(/\/account$/);
  await expect(page.getByRole("heading", { name: "模型调用额度" })).toBeVisible();
  const weekly = page.getByRole("article", { name: "7 天滚动额度" });
  const short = page.getByRole("article", { name: "5 小时滚动额度" });
  await expect(weekly.locator(".quota-available strong")).toHaveText("6,250.00 credits");
  await expect(short.locator(".quota-available strong")).toHaveText("1,250.00 credits");
});
