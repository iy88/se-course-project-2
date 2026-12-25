import { expect, test } from "@playwright/test";
import {
  QA_IDS,
  completedSnapshot,
  contextUsage,
  knownUsage,
  unknownUsage,
} from "./support/fake-qa-api.mjs";
import { setupQaPage as setup, sseFrame } from "./support/setup-qa-page.mjs";
import { assistantMessage, userMessage } from "./support/qa-message-fixtures.mjs";

test("小占比仍显示当前上下文，保留完整 Token 数", async ({ page }) => {
  const { qa } = await setup(page);
  qa.seedSession(
    completedSnapshot({
      contextUsage: { ...contextUsage(2081, 983616), contextLimitTokens: 1000000 },
    }),
  );
  await page.goto(`/qa/${QA_IDS.session}`);
  await page.getByRole("button", { name: "上下文用量 <1%，已用 2081 / 1M tokens" }).click();
  await expect(page.getByRole("tooltip")).toContainText("已用 <1%（剩余 >99%）");
});

test("旧快照的估算与终态待统计字段不显示为实际用量", async ({ page }) => {
  const { qa } = await setup(page);
  const pending = {
    inputStatus: "PENDING",
    outputStatus: "PENDING",
    cacheHitStatus: "PENDING",
    inputTokens: null,
    outputTokens: null,
    cacheHitInputTokens: null,
  };
  qa.seedSession(
    completedSnapshot({
      contextUsage: { ...contextUsage(1393, 120000), countKind: "UPPER_BOUND" },
      messages: [userMessage(), assistantMessage({ queryTokenUsage: pending })],
    }),
  );
  await page.goto(`/qa/${QA_IDS.session}`);
  await page.getByRole("button", { name: "上下文用量缺失" }).click();
  await expect(page.getByRole("tooltip")).not.toContainText(/[%0-9]/);
  await expect(page.getByRole("button", { name: "查看用量" })).toHaveCount(0);
  await expect(page.locator(".qa-token-usage").filter({ hasText: /^用量缺失$/ })).toBeVisible();
});

test("部分用量缺失时保留真实的零值和部分累计值", async ({ page }) => {
  const { qa } = await setup(page);
  const usage = {
    ...knownUsage(30, 12, 0),
    inputStatus: "PARTIAL",
    outputStatus: "UNKNOWN",
    outputTokens: null,
  };
  qa.seedSession(
    completedSnapshot({ messages: [userMessage(), assistantMessage({ queryTokenUsage: usage })] }),
  );
  await page.goto(`/qa/${QA_IDS.session}`);
  await expect(page.getByText("部分用量缺失")).toBeVisible();
  await page.getByRole("button", { name: "查看用量" }).click();
  await expect(page.getByText("输入 30（部分） · 输出 用量缺失 · 缓存命中 0")).toBeVisible();
});

test("完成事件缺用量时保留正文并清除先前数字", async ({ page }) => {
  const { qa } = await setup(page);
  const queued = completedSnapshot({
    throughSeq: "10",
    activeGeneration: { answerVersionId: QA_IDS.answer, state: "RUNNING" },
    messages: [
      userMessage(),
      assistantMessage({
        status: "RUNNING",
        content: "保留这条回答",
        endedAt: undefined,
        queryTokenUsage: knownUsage(111, 22, 0),
      }),
    ],
  });
  qa.seedSession(queued);
  qa.scriptStream(QA_IDS.session, () =>
    [
      sseFrame("10", "snapshot", queued),
      sseFrame("11", "completed", {
        answerVersionId: QA_IDS.answer,
        state: "COMPLETED",
        historyRevision: "12",
        finalCitations: [],
      }),
      sseFrame(null, "subscription_closed", {}),
    ].join(""),
  );
  await page.goto(`/qa/${QA_IDS.session}`);
  await expect(page.locator(".qa-token-usage").filter({ hasText: /^用量缺失$/ })).toBeVisible();
  await expect(page.getByText("保留这条回答")).toBeVisible();
  await expect(page.getByRole("button", { name: "查看用量" })).toHaveCount(0);
});

test("历史里的记录失败保留已提交片段并明确提示失败", async ({ page }) => {
  const { qa } = await setup(page);
  qa.seedSession(
    completedSnapshot({
      messages: [
        userMessage(),
        assistantMessage({
          status: "FAILED",
          failureCode: "QA_OUTPUT_RECORD_FAILED",
          content: "已提交片段",
          queryTokenUsage: unknownUsage(),
        }),
      ],
    }),
  );
  await page.goto(`/qa/${QA_IDS.session}`);
  await expect(page.getByText("已提交片段")).toBeVisible();
  await expect(page.getByRole("alert")).toContainText("回答记录失败，请重新生成。");
  await expect(page.locator(".qa-token-usage").filter({ hasText: /^用量缺失$/ })).toBeVisible();
});

test("失败终态清除旧的上下文用量", async ({ page }) => {
  const { qa } = await setup(page);
  const queued = completedSnapshot({
    throughSeq: "10",
    activeGeneration: { answerVersionId: QA_IDS.answer, state: "RUNNING" },
    messages: [userMessage(), assistantMessage({ status: "RUNNING", endedAt: undefined })],
  });
  qa.seedSession(queued);
  qa.scriptStream(QA_IDS.session, () =>
    [
      sseFrame("10", "snapshot", queued),
      sseFrame("11", "failed", {
        answerVersionId: QA_IDS.answer,
        state: "FAILED",
        historyRevision: "12",
        finalCitations: [],
        code: "QA_OUTPUT_RECORD_FAILED",
        message: "回答记录失败，请重新生成。",
        retryable: true,
        contextUsage: contextUsage(),
        queryTokenUsage: knownUsage(30, 12, 4),
      }),
      sseFrame(null, "subscription_closed", {}),
    ].join(""),
  );
  await page.goto(`/qa/${QA_IDS.session}`);
  await expect(page.getByRole("alert")).toContainText("回答记录失败，请重新生成。");
  await expect(page.getByRole("button", { name: "上下文用量缺失" })).toBeVisible();
});
