import { exemptQuota } from "./support/fake-account-api.mjs";
import { expect, test } from "@playwright/test";
import { createRsbuild } from "@rsbuild/core";
import { createAppConfig } from "../../../rsbuild.shared.mjs";

async function mockFeedbackSubmissions(page, posts) {
  await page.route("**/feedbacks", (route) => {
    const req = route.request();
    posts.push({ body: req.postDataJSON(), key: req.headers()["idempotency-key"] });
    if (posts.length === 1)
      return route.fulfill({ status: 503, json: { code: "UNAVAILABLE", message: "retry" } });
    if (posts.length === 2) return route.fulfill({ json: { feedbackId: "feedback-1" } });
    if (posts.length === 4)
      return route.fulfill({ status: 409, json: { code: "FB-4412", message: "deleted" } });
    return route.fulfill({
      status: 409,
      json: {
        code: "FB-4409",
        message: "duplicate",
        details: { existingFeedbackId: "feedback-1" },
      },
    });
  });
}

async function mockQuota(page) {
  let reads = 0;
  const window = {
    limit: 10,
    remainingCost: 6,
    settledCost: 4,
    quotaWindowState: "ACTIVE",
    windowEndsAt: "2026-12-20T01:00:00Z",
  };
  await page.route("**/account/llm-quota", (route) => {
    reads++;
    if (reads === 1)
      return route.fulfill({ status: 503, json: { code: "UNAVAILABLE", message: "retry" } });
    return route.fulfill({
      json: {
        accountId: "student",
        quotaMode: "STUDENT_OR_TEACHER",
        costUnit: "CREDIT",
        fiveHour: { ...window, remainingCost: reads === 2 ? 6 : 0 },
        sevenDay:
          reads === 2
            ? { ...window, limit: 40, remainingCost: 32 }
            : {
                ...window,
                limit: 40,
                remainingCost: 0,
                settledCost: 40,
                quotaWindowState: "EXHAUSTED",
              },
      },
    });
  });
  return () => reads;
}

async function checkQuotaRefresh(page, click, readCount) {
  await expect(page.getByRole("alert")).toContainText("额度暂不可用");
  await click("重试");
  const quota = page.getByRole("region", { name: "模型调用额度" });
  await expect(quota.getByRole("progressbar", { name: "5 小时已结算额度" })).toHaveAttribute(
    "value",
    "0.4",
  );
  await expect(quota.getByRole("progressbar", { name: "7 天已结算额度" })).toHaveAttribute(
    "value",
    "0.1",
  );
  await expect(page.getByText("剩余 60%")).toBeVisible();
  await expect(quota.getByText("剩余 80%")).toBeVisible();
  await click("生成结束");
  await expect.poll(readCount).toBe(3);
  await expect(quota.getByText("暂被占用")).toBeVisible();
  await expect(quota.getByText("已用完")).toBeVisible();
  await expect(quota.locator("time")).toHaveText("2026年12月20日 09:00");
}

test("问答组件按版本反馈、幂等重试、原反馈异议、额度刷新与归档", async ({ page }) => {
  const config = createAppConfig({ title: "问答组件验收" });
  config.source.entry = { index: "./e2e/qa-preview.tsx" };
  config.server = { host: "127.0.0.1", port: 3194 };
  const build = await createRsbuild({ loadEnv: false, rsbuildConfig: config });
  const server = await build.startDevServer();
  try {
    const posts = [];
    const readCount = await mockQuota(page);
    await mockFeedbackSubmissions(page, posts);
    await page.goto(server.urls[0]);
    const click = (name) => page.getByRole("button", { name, exact: true }).click();
    await checkQuotaRefresh(page, click, readCount);
    await click("反馈回答错误");
    await page.getByLabel("反馈说明").fill("旧版本");
    await click("切换回答");
    await expect(page.getByLabel("反馈说明")).toHaveCount(0);
    await click("反馈回答错误");
    await page.getByLabel("反馈说明").fill("请补充适用条件");
    if (process.env.QUOTA_SCREEN_DIR)
      await page.screenshot({ path: `${process.env.QUOTA_SCREEN_DIR}/answer.png`, fullPage: true });
    await click("提交反馈");
    await expect(page.getByRole("alert")).toBeVisible();
    await click("提交反馈");
    await expect(page.getByText(/已提交反馈，编号 feedback-1/)).toBeVisible();
    expect(posts[1]).toEqual(posts[0]);
    expect(posts[1].body).toEqual({
      targetType: "answer",
      type: "answer_error",
      targetId: "version-2",
      description: "请补充适用条件",
    });
    await click("关闭");
    await page.setViewportSize({ width: 390, height: 844 });
    await click("反馈引用问题");
    await page.getByLabel("反馈说明").fill("页码有误");
    await click("提交反馈");
    await expect(page.getByText("查看原反馈")).toHaveAttribute("href", "/feedback/feedback-1");
    expect(posts[2].body.type).toBe("citation_issue");
    expect(posts[2].body.targetId).toBe("citation-1");
    if (process.env.QUOTA_SCREEN_DIR)
      await page.screenshot({
        path: `${process.env.QUOTA_SCREEN_DIR}/citation.png`,
        fullPage: true,
      });
    await click("关闭");
    await click("反馈回答错误");
    await page.getByLabel("反馈说明").fill("请核对");
    await click("提交反馈");
    await expect(page.getByRole("alert")).toContainText("会话已删除");
    await click("取消");
    await click("打开反馈弹窗");
    const dialog = page.getByRole("dialog");
    await expect(dialog.getByLabel("反馈说明")).toBeVisible();
    await dialog.getByRole("button", { name: "取消" }).click();
    await expect(dialog).toHaveCount(0);
    await click("归档");
    await expect(page.getByRole("button", { name: "反馈引用问题" })).toBeDisabled();
    const adminUsage = exemptQuota("admin");
    await page.route("**/account/llm-quota", (route) => route.fulfill({ json: adminUsage }));
    await page.goto(`${server.urls[0]}?admin=1`);
    const quota = page.getByRole("region", { name: "模型调用额度" });
    await expect(quota.getByRole("img", { name: "不限额" })).toHaveCount(1);
    await expect(quota).toContainText("7.25 credits");
    await expect(quota).not.toContainText(/剩余|重置|%/);
    adminUsage.fiveHour = { knownCost: 2.5, callCount: 1, missingCostCount: 0 };
    await click("生成结束");
    await expect(quota).toContainText("2.50 credits");
  } finally {
    await server.server.close();
  }
});
