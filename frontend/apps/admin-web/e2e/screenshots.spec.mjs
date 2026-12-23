import { readFileSync } from "node:fs";
import { resolve } from "node:path";
import { expect, test } from "@playwright/test";
import { mockAdminApi } from "./support/admin-api.mjs";
import { createCourseReviewDouble } from "./support/course-review-api.mjs";
import { DISABLED_EMAIL, signIn } from "./support/flow.mjs";
import { MOCK_PASSWORD } from "./support/admin-server.mjs";
import { ADMIN_TOKEN, INVITEE, createInvitationFlow } from "./support/invitation-flow.mjs";

// Captures the states this change adds, for the pull-request evidence. Files land in the ignored
// test-results directory, so no screenshot becomes a repository artifact.
test.use({ viewport: { width: 1280, height: 800 } });

const shots = "test-results/screens";

async function shot(page, name) {
  await page.screenshot({ path: `${shots}/${name}.png`, fullPage: true, animations: "disabled" });
}

async function expectStatisticsLayout(page, { mobile }) {
  if (mobile) {
    await expect(page.locator(".statistics-sidebar")).toBeHidden();
    await expect(page.locator(".statistics-subnav-select")).toBeVisible();
    await expect(page.getByRole("navigation", { name: "统计子页" })).toBeHidden();
  } else {
    await expect(page.locator(".statistics-sidebar")).toBeVisible();
    await expect(page.locator(".statistics-subnav-select")).toBeHidden();
    await expect(page.getByRole("navigation", { name: "统计子页" })).toBeVisible();
  }
  const layout = await page.evaluate(() => ({
    documentOverflow: document.documentElement.scrollWidth - document.documentElement.clientWidth,
    overflowing: [
      ...document.querySelectorAll(
        ".statistics-card, .statistics-cards, .statistics-panel, figure.daily-chart, .daily-chart-plot, figure.model-comparison-chart, .model-comparison-row, .model-comparison-track",
      ),
    ]
      .filter((element) => element.scrollWidth > element.clientWidth + 1)
      .map((element) => `${element.className}:${element.scrollWidth}>${element.clientWidth}`),
    icons: [...document.querySelectorAll(".statistics-content svg")].map((element) => {
      const box = element.getBoundingClientRect();
      return { width: box.width, height: box.height };
    }),
  }));
  expect(layout.documentOverflow).toBeLessThanOrEqual(1);
  expect(layout.overflowing).toEqual([]);
  for (const icon of layout.icons) {
    expect(icon.width).toBeGreaterThan(0);
    expect(icon.width).toBeLessThanOrEqual(32);
    expect(icon.height).toBeLessThanOrEqual(32);
  }
}

function learningDailySeries(period) {
  const days = period === "30d" ? 30 : 7;
  return {
    courseVisits: Array.from({ length: days }, (_, index) => 60 + index * 3),
    sectionVisits: Array.from({ length: days }, (_, index) => 120 + index * 5),
    materialVisits: Array.from({ length: days }, (_, index) => 40 + index * 2),
  };
}

function objectDailySeries(period) {
  const days = period === "30d" ? 30 : 7;
  return { visits: Array.from({ length: days }, (_, index) => 10 + index * 2) };
}

async function expectChartSeries(page, expectedSeries) {
  for (const [series, expected] of Object.entries(expectedSeries)) {
    const bars = page.locator(`figure.daily-chart [data-series="${series}"]`);
    await expect
      .poll(() => bars.evaluateAll((elements) => elements.map((bar) => Number(bar.dataset.value))))
      .toEqual(expected);
    const heights = await bars.evaluateAll((elements) =>
      elements.map((bar) => bar.getBoundingClientRect().height),
    );
    expect(heights.every((height) => height > 2)).toBe(true);
  }
}

async function waitForStatisticsChart(page, { period = "7d", series } = {}) {
  const buckets = period === "30d" ? "30" : "7";
  const chart = page.locator("figure.daily-chart").first();
  await expect(chart).toBeVisible();
  await expect(chart).toHaveAttribute("data-bucket-count", buckets);
  await expect(chart.locator(".daily-chart-bucket")).toHaveCount(Number(buckets));
  await expect(chart.locator(".daily-chart-bar").first()).toBeVisible();
  const selected = period === "30d" ? "近 30 天" : "近 7 天";
  const other = period === "30d" ? "近 7 天" : "近 30 天";
  const selectedButton = page.getByRole("button", { name: selected }).first();
  const otherButton = page.getByRole("button", { name: other }).first();
  await expect(selectedButton).toHaveAttribute("aria-pressed", "true");
  await expect(selectedButton).toHaveClass(/is-selected/u);
  await expect(otherButton).toHaveAttribute("aria-pressed", "false");
  if (series) {
    await expectChartSeries(page, series);
  }
}

async function sparseLearning(page) {
  const server = await mockAdminApi(page);
  server.signInAs("ADMIN");
  await page.route(/\/api\/v1\/admin\/statistics\?/u, (route) =>
    route.fulfill({
      status: 200,
      contentType: "application/json",
      body: JSON.stringify({
        activeStudents: 2,
        courseVisits: 7,
        sectionVisits: 9,
        materialVisits: 11,
        from: "2026-12-01T00:00:00Z",
        to: "2026-12-04T00:00:00Z",
        asOf: "2026-12-04T00:00:00Z",
        daily: [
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
        ],
      }),
    }),
  );
  return server;
}

test("登录与错误状态", async ({ page }) => {
  await mockAdminApi(page);
  await page.goto("/sign-in");
  await expect(page.getByRole("button", { name: "登录", exact: true })).toBeEnabled();
  await shot(page, "01-sign-in");
  await signIn(page, { password: "definitely-wrong" });
  await page.getByText("邮箱或密码不正确。").waitFor();
  await shot(page, "02-sign-in-invalid-credentials");
});

test("停用与限流", async ({ page }) => {
  const server = await mockAdminApi(page);
  await signIn(page, { email: DISABLED_EMAIL });
  await page.getByText("该账号已停用，不能进入管理端。").waitFor();
  await shot(page, "03-sign-in-account-disabled");

  server.failOnce("signIn", {
    status: 429,
    code: "ACCOUNT_ENTRY_RATE_LIMITED",
    message: "请求过于频繁。",
    retryAfterSeconds: 30,
  });
  await page.goto("/sign-in");
  await signIn(page);
  await page.getByText(/约 30 秒后可重试/).waitFor();
  await shot(page, "04-sign-in-rate-limited");
});

test("非管理员拒绝页", async ({ page }) => {
  const server = await mockAdminApi(page);
  server.signInAs("STUDENT");
  await page.goto("/accounts");
  await page.getByRole("heading", { name: "当前账号无法进入管理端" }).waitFor();
  await shot(page, "05-forbidden");
});

test("身份依赖故障", async ({ page }) => {
  const server = await mockAdminApi(page);
  server.signInAs("ADMIN");
  server.failOnce("session", {
    status: 503,
    code: "AUTHENTICATION_UNAVAILABLE",
    message: "身份服务暂不可用。",
  });
  await page.goto("/accounts");
  await page.getByRole("heading", { name: "暂时无法确认登录状态" }).waitFor();
  await shot(page, "06-identity-unavailable");
});

test("账号列表与筛选", async ({ page }) => {
  const server = await mockAdminApi(page);
  server.signInAs("ADMIN");
  await page.goto("/accounts");
  await page.locator("table.table").waitFor();
  await shot(page, "07-accounts-list");

  await page.getByLabel("账号状态").selectOption("DISABLED");
  await page.getByRole("button", { name: "查询" }).click();
  await page.locator("tbody tr").first().waitFor();
  await shot(page, "08-accounts-filtered");
});

test("账号详情与启停", async ({ page }) => {
  const server = await mockAdminApi(page);
  server.signInAs("ADMIN");
  await page.goto(`/accounts/${server.accountIds.student}`);
  await page.getByRole("heading", { name: "账号详情" }).waitFor();
  await shot(page, "09-account-detail");

  await page.getByRole("button", { name: "停用账号" }).click();
  await page.getByRole("button", { name: "确认停用" }).click();
  await page.getByText("已停用该账号。").waitFor();
  await shot(page, "10-account-disabled");

  await page.goto(`/accounts/${server.accountIds.teacher}`);
  await page.getByRole("heading", { name: "账号详情" }).waitFor();
  server.bumpAccountRevision(server.accountIds.teacher);
  await page.getByRole("button", { name: "停用账号" }).click();
  await page.getByRole("button", { name: "确认停用" }).click();
  await page.getByText("内容已更新，请刷新后重试。").waitFor();
  await shot(page, "11-account-revision-conflict");

  await page.goto(`/accounts/${server.accountIds.admin}`);
  await expect(page.getByLabel(/变更原因/)).toBeDisabled();
  await expect(page.getByRole("button", { name: "停用账号" })).toBeDisabled();
  await shot(page, "12-account-admin-target-disabled");
});

test("教师资格审批", async ({ page }) => {
  const server = await mockAdminApi(page);
  server.signInAs("ADMIN");
  await page.goto("/teacher-applications");
  await page.locator("table.table").waitFor();
  await shot(page, "13-applications-list");

  await page.goto(`/teacher-applications/${server.accountIds.pendingApplication}`);
  await page.getByRole("heading", { name: "申请详情" }).waitFor();
  await shot(page, "14-application-detail");

  await page.getByRole("button", { name: "驳回" }).click();
  await page.getByRole("button", { name: "确认驳回" }).click();
  await page.getByText("请填写驳回理由（1—500 字）。").waitFor();
  await shot(page, "15-application-reject-reason-required");

  await page.getByLabel(/驳回理由/).fill("请补充任教情况");
  await page.getByRole("button", { name: "确认驳回" }).click();
  await page.getByText("已驳回该申请。").waitFor();
  await shot(page, "16-application-rejected");

  await page.goto(`/teacher-applications/${server.accountIds.decidedApplication}`);
  await page.getByRole("heading", { name: "申请详情" }).waitFor();
  await shot(page, "17-application-already-decided");
});

test("教师邀请提交", async ({ page }) => {
  const server = await mockAdminApi(page);
  server.signInAs("ADMIN");
  await page.goto("/invite-teacher");
  await page.getByLabel("教师邮箱").fill("new.teacher@example.test");
  await page.getByRole("button", { name: "提交邀请" }).click();
  await page.getByText("邀请已提交。").waitFor();
  await shot(page, "18-invite-teacher-submitted");
});

test("登录恢复原账号详情深链", async ({ page }) => {
  const server = await mockAdminApi(page);
  await page.goto(`/accounts/${server.accountIds.student}`);
  await page.getByRole("heading", { name: "管理员登录" }).waitFor();
  await shot(page, "23-deep-link-sign-in");
  await page.getByLabel("邮箱").fill("admin@example.test");
  await page.getByLabel("密码").fill("mock-pass-1234");
  await page.getByRole("button", { name: "登录" }).click();
  await page.getByRole("heading", { name: "账号详情" }).waitFor();
  await shot(page, "24-deep-link-restored-account");
});

test("退出后回到登录页", async ({ page }) => {
  const server = await mockAdminApi(page);
  server.signInAs("ADMIN");
  await page.goto("/accounts");
  await page.locator("table.table").waitFor();
  await page.getByRole("button", { name: /账号菜单/ }).click();
  await page.getByRole("button", { name: "退出登录" }).click();
  await page.getByRole("heading", { name: "管理员登录" }).waitFor();
  await shot(page, "22-signed-out");
});

test("管理员激活与重新获取链接", async ({ page }) => {
  const invitations = createInvitationFlow();
  await mockAdminApi(page, { invitations });
  await page.goto(`/activate?token=${ADMIN_TOKEN}`);
  await page.getByLabel("昵称").waitFor();
  await shot(page, "25-activate-admin");

  invitations.expire();
  await page.goto(`/activate?token=${ADMIN_TOKEN}`);
  await page.getByRole("heading", { name: "重新获取管理员邀请链接" }).waitFor();
  await page.getByLabel("受邀邮箱").fill(INVITEE);
  await page.getByRole("button", { name: "发送邀请链接" }).click();
  await page.getByText(/补发申请已提交/).waitFor();
  await shot(page, "26-resend-admin-invitation");

  await page.goto(`/activate?token=${invitations.currentToken}`);
  await page.getByLabel("昵称").fill("新管理员");
  await page.getByLabel("密码", { exact: true }).fill(MOCK_PASSWORD);
  await page.getByLabel("确认密码").fill(MOCK_PASSWORD);
  await page.getByRole("button", { name: "激活账号" }).click();
  await page.getByText("管理员账号已激活，请登录。").waitFor();
  await page.getByRole("heading", { name: "管理员登录" }).waitFor();
  await shot(page, "27-admin-activated");
});

test("模型用量与反馈处理", async ({ page }) => {
  const server = await mockAdminApi(page);
  server.signInAs("ADMIN");
  const calls = page.getByRole("table", { name: "模型调用明细" });
  await page.goto("/statistics/model-usage");
  await calls.waitFor();
  await expect(page.locator("figure.daily-chart")).toBeVisible();
  await expect(page.locator('figure.daily-chart [data-series="unknown"]').first()).toBeVisible();
  await shot(page, "34-model-usage-summary");

  await calls
    .locator("tbody tr")
    .filter({ hasText: "req-embed-0001" })
    .getByRole("button", { name: "展开" })
    .click();
  // Clicking the trailing action scrolled the wide table; show it from its first column instead.
  await calls.evaluate((table) => table.parentElement?.scrollTo({ left: 0 }));
  await page.evaluate(() => window.scrollTo(0, 0));
  await shot(page, "35-model-usage-call-detail");

  const inbox = page.getByRole("table", { name: "反馈处理列表" });
  await page.goto("/feedback");
  await inbox.waitFor();
  await shot(page, "36-feedback-inbox");

  await inbox
    .locator("tbody tr")
    .filter({
      has: page.getByRole("cell", { name: "示例课程 A · 第 2 章 · 第 1 节", exact: true }),
    })
    .getByRole("button", { name: "查看" })
    .click();
  await page.getByRole("heading", { name: "反馈详情", level: 2 }).waitFor();
  await page.getByRole("button", { name: "查看异议（1）" }).click();
  await page.evaluate(() => window.scrollTo(0, 0));
  await shot(page, "37-feedback-detail");
});

test("管理端统计", async ({ page }) => {
  const server = await mockAdminApi(page);
  server.signInAs("ADMIN");
  await page.goto("/statistics");
  await page.getByRole("heading", { name: "统计概览" }).waitFor();
  await expect(page.locator('.statistics-card[data-state="ready"]')).toHaveCount(4);
  await waitForStatisticsChart(page, { period: "7d", series: learningDailySeries("7d") });
  await expect(page.getByRole("article", { name: "活跃学生" })).toContainText("213");
  await expect
    .poll(() => server.state.statisticsRequests.some((row) => row.period === "7d"))
    .toBe(true);
  await expectStatisticsLayout(page, { mobile: false });
  await shot(page, "38-statistics-desktop");

  await page.goto("/statistics/learning");
  await page.getByRole("heading", { name: "学习统计" }).waitFor();
  await waitForStatisticsChart(page);
  await expectStatisticsLayout(page, { mobile: false });
  await shot(page, "40-statistics-learning");

  await page.goto("/statistics/feedback");
  await page.getByRole("heading", { name: "纠错统计" }).waitFor();
  await page.getByText("1.5 小时").waitFor();
  await waitForStatisticsChart(page);
  await shot(page, "41-statistics-feedback");

  await page
    .getByRole("navigation", { name: "统计子页" })
    .getByRole("link", { name: /对象/ })
    .click();
  await expect(page).toHaveURL(/\/statistics\/objects$/u);
  await page.getByRole("heading", { name: "对象统计" }).waitFor();
  const courseSelect = page.getByLabel("课程", { exact: true });
  await expect(courseSelect).toBeEnabled();
  await courseSelect.selectOption({ label: "数据结构示例课" });
  const selectedCourseId = await courseSelect.inputValue();
  expect(selectedCourseId).toMatch(/^[0-9a-f-]{36}$/u);
  await expect(page.getByRole("heading", { name: "课程：数据结构示例课" })).toBeVisible();
  await expect(page.getByText("128", { exact: true })).toBeVisible();
  await expect(page.getByText("640", { exact: true })).toBeVisible();
  await waitForStatisticsChart(page, { period: "7d", series: objectDailySeries("7d") });
  await expect
    .poll(() => server.state.statisticsRequests.at(-1))
    .toEqual({
      period: "7d",
      objectType: "course",
      objectId: selectedCourseId,
    });
  await shot(page, "42-statistics-objects");
});

test("统计缺日补齐证据", async ({ page }) => {
  await sparseLearning(page);
  await page.goto("/statistics");
  await expect(page.getByRole("heading", { name: "统计概览" })).toBeVisible();
  const chart = page.locator("figure.daily-chart").first();
  await expect(chart).toHaveAttribute("data-bucket-count", "4");
  await expect(chart.locator(".daily-chart-tick.is-partial")).toHaveCount(2);
  await shot(page, "45-statistics-gaps-desktop");
});

async function invitationCancellation(page) {
  const server = await mockAdminApi(page);
  server.signInAs("ADMIN");
  await page.goto("/invite-teacher");
  const row = page
    .getByRole("table", { name: "教师邀请记录" })
    .locator("tbody tr")
    .filter({ hasText: "expired.teacher@example.test" });
  await row.getByRole("button", { name: "取消邀请" }).click();
  await page.getByRole("dialog", { name: "取消教师邀请？" }).waitFor();
  return row;
}

test("管理端找回密码与邀请取消（桌面）", async ({ page }) => {
  await mockAdminApi(page);
  await page.goto("/forgot-password");
  await page.getByRole("button", { name: "重置密码" }).waitFor();
  await shot(page, "28-admin-password-recovery-desktop");

  const row = await invitationCancellation(page);
  await shot(page, "29-invitation-cancel-confirm-desktop");
  await page
    .getByRole("dialog", { name: "取消教师邀请？" })
    .getByRole("button", { name: "确认取消" })
    .click();
  await row.getByText("已取消").waitFor();
  await shot(page, "30-invitation-cancel-result-desktop");
});

test("管理端课程审核封面差异", async ({ page }) => {
  const previousCover = readFileSync(
    resolve("../../../backend/maintenance/src/main/resources/demo/covers/course-cover-0.jpg"),
  );
  const candidateCover = readFileSync(
    resolve("../../../backend/maintenance/src/main/resources/demo/covers/course-cover-1.jpg"),
  );
  const reviews = createCourseReviewDouble({
    coverImages: { previous: previousCover, update: candidateCover },
    coverMediaType: "image/jpeg",
  });
  reviews.setUpdateScenario();
  const server = await mockAdminApi(page, { invitations: reviews });
  server.signInAs("ADMIN");
  await page.goto("/courses");
  await page.getByRole("button", { name: "详情" }).click();
  const comparison = page.locator('section[aria-label="课程封面对比"]');
  await expect(comparison.getByAltText("上一正式快照封面课程封面")).toBeVisible();
  await expect(comparison.getByAltText("本次送审封面课程封面")).toBeVisible();
  await expect
    .poll(async () =>
      comparison
        .locator("img")
        .evaluateAll((images) => images.every((image) => image.complete && image.naturalWidth > 0)),
    )
    .toBe(true);
  await shot(page, "47-admin-course-review-cover");
});

test("管理端课程审核封面移除", async ({ page }) => {
  const previousCover = readFileSync(
    resolve("../../../backend/maintenance/src/main/resources/demo/covers/course-cover-0.jpg"),
  );
  const reviews = createCourseReviewDouble({
    coverBytes: previousCover,
    coverMediaType: "image/jpeg",
  });
  reviews.setUpdateRemovesCover();
  const server = await mockAdminApi(page, { invitations: reviews });
  server.signInAs("ADMIN");
  await page.goto("/courses");
  await page.getByRole("button", { name: "详情" }).click();
  const comparison = page.locator('section[aria-label="课程封面对比"]');
  await expect(comparison.getByAltText("上一正式快照封面课程封面")).toBeVisible();
  await expect(comparison.getByText("本次送审已移除封面")).toBeVisible();
  await expect(comparison.getByAltText("本次送审封面课程封面")).toHaveCount(0);
  await shot(page, "48-admin-course-review-cover-removed");
});

test.describe("移动端管理界面", () => {
  test.use({ viewport: { width: 390, height: 844 }, isMobile: true });

  test("管理端找回密码与邀请取消（移动）", async ({ page }) => {
    await mockAdminApi(page);
    await page.goto("/forgot-password");
    await page.getByRole("button", { name: "重置密码" }).waitFor();
    await shot(page, "31-admin-password-recovery-mobile");

    const row = await invitationCancellation(page);
    await shot(page, "32-invitation-cancel-confirm-mobile");
    await page
      .getByRole("dialog", { name: "取消教师邀请？" })
      .getByRole("button", { name: "确认取消" })
      .click();
    await row.getByText("已取消").waitFor();
    await page
      .getByRole("region", { name: "教师邀请记录" })
      .evaluate((region) => region.scrollTo({ left: 0 }));
    await shot(page, "33-invitation-cancel-result-mobile");
  });

  test("统计缺日补齐（移动）", async ({ page }) => {
    await sparseLearning(page);
    await page.goto("/statistics");
    await expect(page.getByRole("heading", { name: "统计概览" })).toBeVisible();
    const chart = page.locator("figure.daily-chart").first();
    await expect(chart).toHaveAttribute("data-bucket-count", "4");
    await expect(chart.locator(".daily-chart-tick.is-partial")).toHaveCount(2);
    await expectStatisticsLayout(page, { mobile: true });
    await shot(page, "46-statistics-gaps-mobile");
  });

  test("管理端模型用量（移动）", async ({ page }) => {
    const server = await mockAdminApi(page);
    server.signInAs("ADMIN");
    await page.goto("/statistics/model-usage");
    await expect(page.getByRole("heading", { name: "模型用量", level: 2 })).toBeVisible();
    await expect(page.locator("figure.daily-chart")).toBeVisible();
    await expect(page.locator('figure.daily-chart [data-series="unknown"]').first()).toBeVisible();
    await expectStatisticsLayout(page, { mobile: true });
    await shot(page, "44-model-usage-mobile");
  });

  test("管理端统计（移动）", async ({ page }) => {
    const server = await mockAdminApi(page);
    server.signInAs("ADMIN");
    await page.goto("/statistics");
    await page.getByRole("heading", { name: "统计概览" }).waitFor();
    await expect(page.locator('.statistics-card[data-state="ready"]')).toHaveCount(4);
    await waitForStatisticsChart(page, { period: "7d", series: learningDailySeries("7d") });
    await page.getByRole("button", { name: "近 30 天" }).click();
    await waitForStatisticsChart(page, { period: "30d", series: learningDailySeries("30d") });
    await expect(page.getByRole("article", { name: "活跃学生" })).toContainText("512");
    await expect(page.locator('.statistics-card[data-state="ready"]')).toHaveCount(4);
    await expect
      .poll(() => server.state.statisticsRequests.some((row) => row.period === "30d"))
      .toBe(true);
    await expectStatisticsLayout(page, { mobile: true });
    await expect(page.getByRole("combobox", { name: "统计子页" })).toHaveValue("/statistics");
    await shot(page, "39-statistics-mobile");

    await page.goto("/statistics/learning");
    await page.getByRole("heading", { name: "学习统计" }).waitFor();
    await waitForStatisticsChart(page);
    await expectStatisticsLayout(page, { mobile: true });
    await expect(page.getByRole("combobox", { name: "统计子页" })).toHaveValue(
      "/statistics/learning",
    );
    await shot(page, "43-statistics-learning-mobile");
  });
});

test("captures reopened first publication without a previous snapshot", async ({ page }) => {
  const reviews = createCourseReviewDouble();
  Object.assign(reviews.state.request, {
    status: "APPROVED",
    publicationProgress: "PUBLISHED",
  });
  const server = await mockAdminApi(page, { invitations: reviews });
  server.signInAs("ADMIN");
  await page.goto("/courses");
  await page.getByRole("button", { name: "详情" }).click();
  await expect(page.locator('section[aria-label="上一正式快照"]')).toContainText(
    "首发申请没有上一正式快照。",
  );
  await expect(page.getByText("已发布", { exact: true })).toBeVisible();
  await shot(page, "49-admin-first-publication-history");
});

test("captures a course review opened from the notification inbox", async ({ page }) => {
  const reviews = createCourseReviewDouble();
  const server = await mockAdminApi(page, { invitations: reviews });
  server.signInAs("ADMIN");
  await page.goto("/notifications");
  await page.getByRole("button", { name: "查看课程审核详情" }).click();
  await expect(page).toHaveURL(/\/courses\?reviewRequestId=/u);
  await expect(page.getByRole("heading", { name: "课程审核详情" })).toBeVisible();
  await expect(page.getByText("示例课程", { exact: true }).first()).toBeVisible();
  await shot(page, "50-admin-notification-course-review");
});
