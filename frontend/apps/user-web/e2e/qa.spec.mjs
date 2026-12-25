import { expect, test } from "@playwright/test";
import { createReadingDouble, READING_IDS } from "./support/fake-reading-api.mjs";
import {
  QA_IDS,
  citation,
  completedSnapshot,
  contextUsage,
  knownUsage,
  unknownUsage,
} from "./support/fake-qa-api.mjs";
import { contextLimitAlert, setupQaPage as setup, sseFrame } from "./support/setup-qa-page.mjs";

const userMessage = (overrides = {}) => ({
  messageId: QA_IDS.question,
  parentMessageId: null,
  role: "USER",
  text: "解释低通滤波",
  attachments: [],
  createdAt: new Date().toISOString(),
  ...overrides,
});

const assistantMessage = (overrides = {}) => ({
  messageId: QA_IDS.answer,
  parentMessageId: QA_IDS.question,
  role: "ASSISTANT",
  status: "COMPLETED",
  thinking: null,
  content: "",
  queryTokenUsage: unknownUsage(),
  createdAt: new Date().toISOString(),
  endedAt: new Date().toISOString(),
  ...overrides,
});

test("新会话延迟创建，超限和额度拒绝保留草稿", async ({ page }) => {
  const { qa } = await setup(page);
  await page.goto("/qa");
  await expect(page.getByRole("heading", { name: "问答", level: 1 })).toBeVisible();
  await expect(page.getByRole("heading", { name: "有什么可以帮你？" })).toBeVisible();
  const groups = page.locator(".qa-history-group h3");
  await expect(groups).toHaveText(["今天", "昨天", "更早"]);
  await expect(page.getByRole("button", { name: "生成选项，思考强度中" })).toHaveText("思考 · 中");
  expect(qa.state.requests.some((item) => item.method === "POST")).toBe(false);

  const input = page.getByRole("textbox", { name: "输入问题" });
  await input.fill("什么是低通滤波？");
  qa.failNextGeneration({
    status: 422,
    code: "QA_CONTEXT_LIMIT_EXCEEDED",
    message: "本轮输入超出模型上下文上限，请缩短输入或新建会话。",
  });
  await page.getByRole("button", { name: "发送" }).click();
  const alert = contextLimitAlert(page);
  await expect(alert.getByRole("link", { name: "新建对话" })).toHaveAttribute("href", "/qa");
  await page.getByRole("button", { name: "预览" }).click();
  await alert.getByRole("button", { name: "编辑问题" }).click();
  await expect(input).toBeFocused();
  await expect(input).toHaveValue("什么是低通滤波？");

  qa.failNextGeneration({
    status: 429,
    code: "MODEL_BUDGET_EXCEEDED",
    message: "模型调用额度已用完。",
  });
  await page.getByRole("button", { name: "发送" }).click();
  await expect(page.getByRole("alert").filter({ hasText: "模型调用额度已用完" })).toBeVisible();
  await expect(input).toHaveValue("什么是低通滤波？");
  const sessionPosts = qa.state.requests.filter(
    (item) => item.method === "POST" && item.pathname === "/api/v1/qa/sessions",
  );
  expect(sessionPosts).toHaveLength(1);

  await page.getByRole("button", { name: "发送" }).click();
  await expect(page.getByText("什么是低通滤波？").first()).toBeVisible();
  await expect(page.getByText("正在生成回答…")).toBeVisible();
  await expect(input).toHaveValue("");
  expect(
    qa.state.requests.filter(
      (item) => item.method === "POST" && item.pathname === "/api/v1/qa/sessions",
    ),
  ).toHaveLength(1);
  const generation = qa.state.requests.find((item) => item.pathname.endsWith("/generations"));
  expect(generation.body).toMatchObject({
    operation: "ASK",
    text: "什么是低通滤波？",
    base: { tailAnswerVersionId: null, historyRevision: "0" },
    options: { queryRewriteEnabled: false, thinkingLevel: "MEDIUM" },
  });
});

test("渲染会话、引用面板、上下文圆环、编辑分支和重新生成", async ({ page }) => {
  const { qa } = await setup(page);
  await page.goto(`/qa/${QA_IDS.session}`);
  await expect(page.getByRole("heading", { name: "解释低通滤波", level: 1 })).toBeVisible();
  await expect(page.locator(".qa-origin-line")).toContainText("数据结构");
  await expect(page.locator(".qa-topbar").getByRole("status")).toHaveCount(0);
  const messageList = page.locator(".qa-message-list");
  await expect(page.locator("[data-aui-thread-root]")).toHaveCount(1);
  await expect(messageList.getByText("解释低通滤波")).toBeVisible();
  await expect(messageList.getByText("低通滤波保留低频成分，抑制高频噪声。")).toBeVisible();
  await expect(messageList.locator(".qa-message-assistant")).toHaveAttribute(
    "data-message-id",
    QA_IDS.answer,
  );
  await expect(page.getByText("已完成")).toHaveCount(0);
  await expect(page.getByText("输入 30 · 输出 12 · 缓存命中 4")).toHaveCount(0);
  await page.getByRole("button", { name: "查看用量" }).click();
  await expect(page.getByText("输入 30 · 输出 12 · 缓存命中 4")).toBeVisible();
  await expect(page.getByRole("button", { name: "展开模型思考" })).toBeVisible();
  await expect(page.getByText("先核对定义。")).toHaveCount(0);
  await page.getByRole("button", { name: "展开模型思考" }).click();
  await expect(page.getByText("先核对定义。")).toBeVisible();
  await page.getByRole("button", { name: "收起模型思考" }).click();
  await expect(page.getByText("先核对定义。")).toHaveCount(0);

  const ring = page.getByRole("button", { name: /上下文用量 14%/ });
  await ring.click();
  const tooltip = page.getByRole("tooltip");
  await expect(tooltip).toBeVisible();
  await expect(tooltip).toHaveCSS("background-color", "rgb(255, 255, 255)");
  await expect(tooltip.locator("p")).toHaveText([
    "上下文窗口",
    "已用 14%（剩余 86%）",
    "18K / 128K tokens",
  ]);
  await expect(tooltip).toContainText("已用 14%（剩余 86%）");
  await expect(tooltip).toContainText("18K / 128K tokens");
  await page.keyboard.press("Escape");

  await page.getByRole("button", { name: "查看引用 1" }).click();
  const citationPanel = page.getByRole("complementary", { name: "引用来源" });
  await expect(citationPanel).toBeVisible();
  await expect(citationPanel.getByRole("heading", { name: "信号与系统" })).toBeVisible();
  await expect(citationPanel.getByText("第 3 页", { exact: true })).toBeVisible();
  await expect(citationPanel.locator('[title*="PAGE/p="]')).toHaveCount(0);
  const openLink = citationPanel.getByRole("link", { name: "打开资料" });
  await expect(openLink).toHaveAttribute(
    "href",
    new RegExp(
      `/api/v1/qa/sessions/${QA_IDS.session}/answers/${QA_IDS.answer}/citations/${QA_IDS.citation}/open\\?visitId=`,
    ),
  );
  await citationPanel.getByRole("button", { name: "反馈引用" }).click();
  const feedbackDialog = page.getByRole("dialog", { name: "反馈" });
  await expect(feedbackDialog).toBeVisible();
  await feedbackDialog.getByLabel("反馈说明").fill("引用位置不准确");
  await feedbackDialog.getByRole("button", { name: "提交反馈" }).click();
  await expect(feedbackDialog.getByText(/已提交反馈/)).toBeVisible();
  const feedbackRequest = qa.state.requests.find((item) => item.pathname === "/api/v1/feedbacks");
  expect(feedbackRequest.body).toMatchObject({
    targetType: "citation",
    targetId: QA_IDS.citation,
    type: "citation_issue",
    description: "引用位置不准确",
  });
  await feedbackDialog.getByRole("button", { name: "关闭", exact: true }).click();

  // Editing creates a sibling question version and switches to the new path.
  await page.locator(".qa-message-user").getByRole("button", { name: "编辑" }).click();
  const input = page.getByRole("textbox", { name: "输入问题" });
  await expect(input).toHaveValue("解释低通滤波");
  await input.fill("解释低通滤波（修改版）");
  await page.getByRole("button", { name: "预览" }).click();
  await expect(page.locator(".qa-composer-preview")).toContainText("解释低通滤波（修改版）");
  await page.getByRole("button", { name: "返回编辑" }).click();
  await page.getByRole("button", { name: "发送修改" }).click();
  await expect(page.getByText("修改后的回答：低通滤波用于保留低频信号。")).toBeVisible();
  await expect(page.locator(".qa-branch-nav").first()).toContainText("版本 2 / 2");
  const editRequest = qa.state.requests.find((item) => item.body?.operation === "EDIT");
  expect(editRequest.body).toMatchObject({
    operation: "EDIT",
    targetMessageId: QA_IDS.question,
    text: "解释低通滤波（修改版）",
  });
  expect(editRequest.body.attachmentIds).toBeUndefined();

  // Switching back to the first version calls QA-06 and applies the returned snapshot.
  qa.answerSwitch(QA_IDS.session, {
    [QA_IDS.answer]: completedSnapshot({ contextUsage: contextUsage(32000) }),
  });
  await page.getByRole("button", { name: "上一版本" }).first().click();
  await expect(page.getByText("低通滤波保留低频成分，抑制高频噪声。")).toBeVisible();
  await expect(
    page.getByRole("button", { name: "上下文用量 25%，已用 32K / 128K tokens" }),
  ).toBeVisible();
  const switchRequest = qa.state.requests.find(
    (item) => item.method === "PUT" && item.pathname.endsWith("/active-answer"),
  );
  expect(switchRequest.body).toMatchObject({ answerVersionId: QA_IDS.answer });
  expect(switchRequest.body.expectedHistoryRevision).toBe("3");

  await page.getByRole("button", { name: "重新生成" }).click();
  await expect
    .poll(() => qa.state.requests.find((item) => item.body?.operation === "REGENERATE")?.body)
    .toMatchObject({
      operation: "REGENERATE",
      targetMessageId: QA_IDS.answer,
    });
  await expect(page.getByText("正在生成回答…")).toBeVisible();
});

test("删除用户消息及归档只读和失败回答重试", async ({ page }) => {
  const { qa } = await setup(page);
  await page.goto(`/qa/${QA_IDS.session}`);
  await page.locator(".qa-message-user").getByRole("button", { name: "删除" }).click();
  const dialog = page.getByRole("dialog", { name: "删除这条提问？" });
  await expect(dialog).toBeVisible();
  await dialog.getByRole("button", { name: "确认删除" }).click();
  await expect(page.getByText("低通滤波保留低频成分，抑制高频噪声。")).toHaveCount(0);
  const deleteRequest = qa.state.requests.find(
    (item) => item.method === "DELETE" && item.pathname.includes("/messages/"),
  );
  expect(deleteRequest.query).toMatchObject({ expectedHistoryRevision: "2" });

  const failedSnapshot = completedSnapshot({
    sessionId: QA_IDS.yesterdaySession,
    origin: { type: "DIRECT" },
    historyRevision: "4",
    throughSeq: "4",
    messages: [
      userMessage(),
      assistantMessage({
        status: "FAILED",
        failureCode: "MODEL_FAILURE",
        content: "失败前已生成的片段。",
        queryTokenUsage: unknownUsage(),
      }),
    ],
    sourceSummaries: [],
  });
  qa.seedSession(failedSnapshot, { title: "失败回答" });
  await page.goto(`/qa/${QA_IDS.yesterdaySession}`);
  await expect(page.getByText("失败前已生成的片段。")).toBeVisible();
  const failureAlert = page.getByRole("alert").filter({ hasText: "回答生成失败，请稍后重试。" });
  await expect(failureAlert).toBeVisible();
  await expect(failureAlert).not.toContainText("MODEL_FAILURE");
  await expect(failureAlert.getByRole("button", { name: "重试" })).toBeVisible();
  await expect(page.getByRole("button", { name: "重新生成" })).toHaveCount(0);
  await page.getByRole("button", { name: "重试" }).click();
  await expect
    .poll(() =>
      qa.state.requests.some(
        (item) =>
          item.body?.operation === "REGENERATE" && item.body?.targetMessageId === QA_IDS.answer,
      ),
    )
    .toBe(true);
  await expect(page.getByText("正在生成回答…")).toBeVisible();

  const archivedSnapshot = completedSnapshot({
    sessionId: QA_IDS.earlierSession,
    origin: { type: "DIRECT" },
    archivedAt: new Date().toISOString(),
    archiveReason: "SOURCE_EXPIRED",
  });
  qa.seedSession(archivedSnapshot, { title: "低通滤波的原理与应用" });
  await page.goto(`/qa/${QA_IDS.earlierSession}`);
  await expect(page.locator(".qa-topbar h1")).toHaveText("低通滤波的原理与应用");
  await expect(page.locator(".qa-topbar").getByRole("status")).toHaveText("已归档");
  await expect(page.locator(".qa-thread")).not.toContainText("已归档");
  await expect(page.locator(".qa-composer-area")).toHaveCount(0);
  await expect(page.locator(".qa-topbar").getByRole("link", { name: "新建问答" })).toHaveAttribute(
    "href",
    "/qa",
  );
  await expect(page.locator(".qa-main")).not.toContainText("SOURCE_EXPIRED");
  await expect(page.getByRole("textbox", { name: "输入问题" })).toHaveCount(0);
  const archivedMessages = page.locator(".qa-message-list");
  await expect(archivedMessages.getByRole("button", { name: "编辑" })).toHaveCount(0);
  await expect(archivedMessages.getByRole("button", { name: "删除" })).toHaveCount(0);
  await page.getByRole("button", { name: "查看引用 1" }).click();
  const archivedCitation = page.getByRole("complementary", { name: "引用来源" });
  await expect(archivedCitation).toBeVisible();
  await expect(archivedCitation.getByRole("button", { name: "反馈引用" })).toHaveCount(0);
  await expect(page.getByRole("link", { name: "新建问答" }).first()).toBeVisible();
});

test("窄屏归档会话保留标题、归档标签和新建入口，历史未加载也有标题", async ({ page }) => {
  const { qa } = await setup(page);
  const title = "我想下次课接着核对这些临时资料，原件和观测笔记该怎样保存？";
  const snapshot = completedSnapshot({
    archivedAt: new Date().toISOString(),
    archiveReason: "ATTACHMENT_UNAVAILABLE",
  });
  snapshot.messages[0].text = title;
  qa.seedSession(snapshot, { title });
  await page.route("**/api/v1/qa/sessions?**", (route) =>
    route.fulfill({ json: { items: [], page: 1, size: 20, total: 0 } }),
  );
  await page.setViewportSize({ width: 375, height: 740 });
  await page.goto(`/qa/${QA_IDS.session}`);
  const bar = page.locator(".qa-topbar");
  await expect(bar.getByRole("heading")).toHaveText(title);
  await expect(bar.getByRole("status")).toHaveText("已归档");
  await expect(bar.getByRole("link", { name: "返回课程" })).toBeInViewport();
  await expect(page.locator(".qa-main")).not.toContainText("ATTACHMENT_UNAVAILABLE");
  expect(await bar.evaluate((node) => node.scrollWidth <= node.clientWidth)).toBe(true);
  const create = bar.getByRole("link", { name: "新建问答" });
  await expect(create).toBeInViewport();
  await create.click();
  await expect(page.getByRole("textbox", { name: "输入问题" })).toBeVisible();
  await expect(bar.getByRole("status")).toHaveCount(0);
});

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

test("SSE 增量幂等、完成事件与游标缺口重连", async ({ page }) => {
  const { qa } = await setup(page);
  const queuedSnapshot = completedSnapshot({
    historyRevision: "10",
    throughSeq: "10",
    activeGeneration: { answerVersionId: QA_IDS.answer, state: "RUNNING" },
    messages: [userMessage(), assistantMessage({ status: "RUNNING", endedAt: undefined })],
    sourceSummaries: [],
  });
  qa.seedSession(queuedSnapshot, { title: "流式会话" });
  qa.scriptStream(QA_IDS.session, () =>
    [
      sseFrame("10", "snapshot", queuedSnapshot),
      sseFrame("11", "delta", {
        answerVersionId: QA_IDS.answer,
        channel: "CONTENT",
        textAppend: "低通",
      }),
      sseFrame("11", "delta", {
        answerVersionId: QA_IDS.answer,
        channel: "CONTENT",
        textAppend: "重复",
      }),
      sseFrame("12", "delta", {
        answerVersionId: QA_IDS.answer,
        channel: "CONTENT",
        textAppend: "滤波。",
      }),
      sseFrame("13", "completed", {
        answerVersionId: QA_IDS.answer,
        state: "COMPLETED",
        historyRevision: "12",
        finalCitations: [citation(QA_IDS.citation, QA_IDS.answer)],
        queryTokenUsage: knownUsage(30, 12, 4),
        contextUsage: contextUsage(22000, 120000),
      }),
      sseFrame(null, "subscription_closed", {}),
    ].join(""),
  );
  await page.goto(`/qa/${QA_IDS.session}`);
  await expect(page.getByText("低通滤波。")).toBeVisible();
  await expect(page.getByText("重复")).toHaveCount(0);
  await expect(page.getByText("已完成")).toHaveCount(0);
  await page.getByRole("button", { name: "查看用量" }).click();
  await expect(page.getByText("输入 30 · 输出 12 · 缓存命中 4")).toBeVisible();
  await expect(page.getByRole("button", { name: /上下文用量 17%/ })).toBeVisible();
  await expect(page.getByText("正在生成回答…")).toHaveCount(0);
});

test("SSE 游标缺口时重建快照并按 Last-Event-ID 重连", async ({ page }) => {
  const { qa } = await setup(page);
  const gapSnapshot = completedSnapshot({
    sessionId: QA_IDS.yesterdaySession,
    origin: { type: "DIRECT" },
    historyRevision: "10",
    throughSeq: "10",
    activeGeneration: { answerVersionId: QA_IDS.answer, state: "RUNNING" },
    messages: [userMessage(), assistantMessage({ status: "RUNNING", endedAt: undefined })],
    sourceSummaries: [],
  });
  qa.seedSession(gapSnapshot, { title: "缺口会话" });
  const recoveredSnapshot = {
    ...gapSnapshot,
    historyRevision: "11",
    throughSeq: "12",
    activeGeneration: { answerVersionId: QA_IDS.answer, state: "RUNNING" },
    messages: [
      userMessage(),
      assistantMessage({
        status: "RUNNING",
        content: "已恢复片段",
        endedAt: undefined,
      }),
    ],
  };
  qa.scriptStream(QA_IDS.yesterdaySession, ({ connection }) => {
    if (connection === 1) {
      return [
        sseFrame("10", "snapshot", gapSnapshot),
        ": heartbeat\n\n",
        sseFrame("12", "delta", {
          answerVersionId: QA_IDS.answer,
          channel: "CONTENT",
          textAppend: "不应应用",
        }),
      ].join("");
    }
    return [
      sseFrame("12", "snapshot", recoveredSnapshot),
      sseFrame("13", "delta", {
        answerVersionId: QA_IDS.answer,
        channel: "CONTENT",
        textAppend: "继续。",
      }),
      sseFrame("14", "completed", {
        answerVersionId: QA_IDS.answer,
        state: "COMPLETED",
        historyRevision: "12",
        finalCitations: [],
        queryTokenUsage: knownUsage(18, 6, 0),
        contextUsage: contextUsage(12000, 120000),
      }),
      sseFrame(null, "subscription_closed", {}),
    ].join("");
  });
  await page.goto(`/qa/${QA_IDS.yesterdaySession}`);
  await expect(page.getByText("已恢复片段继续。")).toBeVisible();
  await expect(page.getByText("不应应用")).toHaveCount(0);
  const eventRequests = qa.state.requests.filter(
    (item) => item.pathname === `/api/v1/qa/sessions/${QA_IDS.yesterdaySession}/events`,
  );
  expect(eventRequests).toHaveLength(2);
  expect(eventRequests[0].lastEventId).toBe("10");
  expect(eventRequests[1].lastEventId).toBe("10");
});

test("附件上传繁忙、失败与过期状态", async ({ page }) => {
  const { qa } = await setup(page);
  await page.goto("/qa");
  const editor = page.getByRole("textbox", { name: "输入问题" });
  await editor.fill("附件里是什么？");
  const initial = await editor.boundingBox();
  const release = qa.holdUpload();
  await page.locator("input[type=file]").setInputFiles({
    name: "notes.pdf",
    mimeType: "application/pdf",
    buffer: Buffer.from("sample pdf bytes"),
  });
  await expect(page.locator(".qa-upload-item").getByText("正在上传…")).toBeVisible();
  await expect(page.getByRole("button", { name: "附件上传中…" })).toBeDisabled();
  expect(await editor.boundingBox()).toEqual(initial);
  release();
  await expect(page.getByRole("link", { name: "打开附件 notes.pdf" })).toBeVisible();
  await expect(page.locator(".qa-topbar h1")).toHaveText("问答");
  expect(await editor.boundingBox()).toEqual(initial);
  await expect(page.getByRole("button", { name: "发送" })).toBeEnabled();
  await page.getByRole("button", { name: "发送" }).click();
  await expect(page.locator(".qa-message-attachments")).toContainText("notes.pdf");
  await expect(page.locator(".qa-welcome")).toHaveCount(0);
  expect((await editor.boundingBox()).y).toBeGreaterThan(initial.y);
  const ask = qa.state.requests.find((item) => item.body?.operation === "ASK");
  expect(ask.body.attachmentIds).toHaveLength(1);

  const expiredSnapshot = completedSnapshot({
    sessionId: QA_IDS.yesterdaySession,
    origin: { type: "DIRECT" },
    messages: [
      userMessage({
        attachments: [
          {
            attachmentId: QA_IDS.attachment,
            filename: "expired.pdf",
            mediaType: "application/pdf",
            sizeBytes: 2048,
            expiresAt: "2026-12-01T00:00:00Z",
            availability: "EXPIRED",
          },
          {
            attachmentId: "a7012654-aabe-426e-95b1-86bdcc692d61",
            filename: "missing.pdf",
            mediaType: "application/pdf",
            sizeBytes: 2048,
            expiresAt: null,
            availability: "MISSING",
          },
        ],
      }),
      assistantMessage({ queryTokenUsage: unknownUsage() }),
    ],
    sourceSummaries: [],
  });
  qa.seedSession(expiredSnapshot, { title: "过期附件" });
  await page.goto(`/qa/${QA_IDS.yesterdaySession}`);
  const missing = page.getByRole("article", { name: "附件 missing.pdf" });
  await expect(missing).toContainText("原件缺失");
  await expect(missing).not.toContainText("过期");
  await expect(missing.getByRole("link")).toHaveCount(0);
  const expiredCard = page.getByRole("article", { name: "附件 expired.pdf" });
  await expect(expiredCard).toContainText("文件已过期");
  await expect(expiredCard.getByRole("link")).toHaveCount(0);
  await expect(expiredCard.getByRole("button")).toHaveCount(0);
});

test("历史分组、分页、删除与移动端抽屉和长历史", async ({ page }) => {
  const { qa } = await setup(page);
  const baseTime = Date.now();
  for (let index = 0; index < 22; index += 1) {
    const sessionId = `11111111-1111-4111-8111-1${String(index).padStart(11, "0")}`;
    qa.seedSession(
      completedSnapshot({
        sessionId,
        origin: { type: "DIRECT" },
        messages: [
          userMessage({
            messageId: `22222222-2222-4222-8222-2${String(index).padStart(11, "0")}`,
            text: `额外会话 ${index + 1}`,
          }),
        ],
        tailAnswerVersionId: null,
        activeGeneration: null,
        sourceSummaries: [],
        historyRevision: "1",
        throughSeq: "1",
      }),
      {
        title: `额外会话 ${index + 1}`,
        lastActivityAt: new Date(baseTime - (index + 2) * 24 * 60 * 60 * 1000).toISOString(),
      },
    );
  }
  await page.goto("/qa");
  await expect(page.locator(".qa-history-item")).toHaveCount(20);
  await expect(page.locator(".qa-history-item").first()).toContainText("解释低通滤波");
  await page.getByRole("button", { name: "加载更早记录" }).click();
  await expect(page.locator(".qa-history-item")).toHaveCount(25);

  await page.goto(`/qa/${QA_IDS.session}`);
  await expect(page.getByText("低通滤波保留低频成分，抑制高频噪声。")).toBeVisible();
  await page.mouse.move(640, 420);
  const deleteSession = page.getByRole("button", { name: "删除会话 解释低通滤波" });
  await expect(deleteSession).toHaveCSS("opacity", "0");
  await deleteSession.focus();
  await expect(deleteSession).toHaveCSS("opacity", "1");
  await deleteSession.click();
  await page.getByRole("button", { name: "确认删除" }).click();
  await expect(page).toHaveURL(/\/qa$/);
  const deletion = qa.state.requests.find(
    (item) => item.method === "DELETE" && item.pathname === `/api/v1/qa/sessions/${QA_IDS.session}`,
  );
  expect(deletion).toBeTruthy();
});

test("长会话只滚动消息，页面、标题栏和输入区保持在视口内", async ({ page }) => {
  const { qa } = await setup(page);
  const snapshot = completedSnapshot();
  snapshot.messages[1].content = "观测结果与温差变化。\n\n".repeat(60);
  qa.seedSession(snapshot, { title: "温差变化" });
  await page.goto(`/qa/${QA_IDS.session}`);
  await expect(page.locator(".qa-topbar h1")).toHaveText("温差变化");
  const scroll = page.locator(".qa-message-scroll");
  for (const [width, height] of [
    [1792, 1048],
    [1280, 520],
    [390, 844],
  ]) {
    await page.setViewportSize({ width, height });
    await expect
      .poll(() => scroll.evaluate((node) => node.scrollHeight > node.clientHeight))
      .toBe(true);
    const sizes = await scroll.evaluate((node) => {
      const header = document.querySelector(".app-header");
      const workspace = document.querySelector(".qa-workspace");
      node.scrollTop = 80;
      return {
        document: document.documentElement.scrollHeight,
        header: header.offsetHeight,
        workspace: workspace.offsetHeight,
        scrollTop: node.scrollTop,
        bottom: document.querySelector(".qa-composer-area").getBoundingClientRect().bottom,
      };
    });
    expect(sizes.header + sizes.workspace).toBe(height);
    expect(sizes.document).toBe(height);
    expect(sizes.bottom).toBeCloseTo(height, 0);
    expect(sizes.scrollTop).toBe(80);
  }
});

test("长历史与移动端历史抽屉保持滚动位置", async ({ page }) => {
  const { qa } = await setup(page);
  // Long history keeps its scroll position and offers a jump-to-latest action.
  const longMessages = [];
  for (let index = 0; index < 30; index += 1) {
    const questionId = `22222222-2222-4222-8222-3${String(index).padStart(11, "0")}`;
    const answerId = `33333333-3333-4333-8333-3${String(index).padStart(11, "0")}`;
    longMessages.push({
      messageId: questionId,
      parentMessageId:
        index === 0 ? null : `33333333-3333-4333-8333-3${String(index - 1).padStart(11, "0")}`,
      role: "USER",
      text: `第 ${index + 1} 个问题`,
      attachments: [],
      createdAt: new Date().toISOString(),
    });
    longMessages.push({
      messageId: answerId,
      parentMessageId: questionId,
      role: "ASSISTANT",
      status: "COMPLETED",
      thinking: null,
      content: `第 ${index + 1} 个回答，包含一段用于撑开页面高度的说明文本。`,
      queryTokenUsage: knownUsage(10, 5, 0),
      createdAt: new Date().toISOString(),
      endedAt: new Date().toISOString(),
    });
  }
  const longSnapshot = completedSnapshot({
    sessionId: QA_IDS.earlierSession,
    origin: { type: "DIRECT" },
    messages: longMessages,
    tailAnswerVersionId: longMessages.at(-1).messageId,
    sourceSummaries: [],
    historyRevision: "60",
    throughSeq: "60",
  });
  qa.seedSession(longSnapshot, { title: "长历史会话" });
  await page.setViewportSize({ width: 390, height: 844 });
  await page.goto(`/qa/${QA_IDS.earlierSession}`);
  await expect(page.getByRole("button", { name: "打开历史会话" })).toBeVisible();
  const scroll = page.locator(".qa-message-scroll");
  await expect
    .poll(async () =>
      scroll.evaluate((element) => element.scrollHeight > element.clientHeight + 200),
    )
    .toBe(true);
  await scroll.evaluate((element) => {
    element.scrollTop = 0;
    element.dispatchEvent(new Event("scroll"));
  });
  await expect(page.getByRole("button", { name: "回到最新" })).toBeVisible();
  await page.getByRole("button", { name: "回到最新" }).click();
  await expect
    .poll(async () =>
      scroll.evaluate(
        (element) => element.scrollHeight - element.scrollTop - element.clientHeight < 20,
      ),
    )
    .toBe(true);

  await page.getByRole("button", { name: "打开历史会话" }).click();
  await expect(page.locator(".qa-sidebar")).toHaveClass(/is-open/);
  await page
    .locator(".qa-sidebar")
    .getByRole("link", { name: /长历史会话/ })
    .click();
  await expect(page.locator(".qa-sidebar")).not.toHaveClass(/is-open/);
});

test("移动端引用底部抽屉与历史抽屉互斥", async ({ page }) => {
  const { qa } = await setup(page);
  await page.setViewportSize({ width: 390, height: 844 });
  await page.goto(`/qa/${QA_IDS.session}`);
  await expect(page.getByRole("button", { name: "打开历史会话" })).toBeVisible();
  const historyTrigger = page.getByRole("button", { name: "打开历史会话" });
  await historyTrigger.click();
  await expect(page.locator(".qa-sidebar")).toHaveClass(/is-open/);
  await page.keyboard.press("Escape");
  await expect(page.locator(".qa-sidebar")).not.toHaveClass(/is-open/);
  await expect(historyTrigger).toBeFocused();
  const citationTrigger = page.getByRole("button", { name: "查看引用 1" });
  await citationTrigger.click();
  await expect(page.locator(".qa-citation-panel")).toBeVisible();
  await expect(page.locator(".qa-sidebar")).not.toHaveClass(/is-open/);
  await page.keyboard.press("Escape");
  await expect(page.locator(".qa-citation-panel")).toHaveCount(0);
  await expect(citationTrigger).toBeFocused();
  expect(qa.state.requests.some((item) => item.pathname.endsWith("/events"))).toBe(true);
});

test("移动端历史抽屉约束在视口内并保留两档额度", async ({ page }) => {
  await setup(page);
  await page.setViewportSize({ width: 390, height: 844 });
  await page.goto(`/qa/${QA_IDS.session}`);
  await page.getByRole("button", { name: "打开历史会话" }).click();
  const sidebar = page.locator(".qa-sidebar");
  await expect(sidebar).toHaveClass(/is-open/);
  const fiveHour = page.getByRole("progressbar", { name: "5 小时已结算额度" });
  const sevenDay = page.getByRole("progressbar", { name: "7 天已结算额度" });
  await expect(fiveHour).toBeInViewport();
  await expect(sevenDay).toBeInViewport();
  const narrowBox = await sidebar.boundingBox();
  expect(narrowBox).not.toBeNull();
  expect(narrowBox.y).toBeGreaterThanOrEqual(63);
  expect(narrowBox.y + narrowBox.height).toBeLessThanOrEqual(844);

  await page.setViewportSize({ width: 390, height: 600 });
  await expect(sidebar).toHaveClass(/is-open/);
  await sidebar.evaluate((element) => {
    element.scrollTop = element.scrollHeight;
  });
  await expect(sevenDay).toBeInViewport();
  await expect(fiveHour).toBeInViewport();
  const shortBox = await sidebar.boundingBox();
  expect(shortBox).not.toBeNull();
  expect(shortBox.y + shortBox.height).toBeLessThanOrEqual(600);
});

test("已建立流收到关闭事件且仍有权限时重新核验并恢复会话", async ({ page }) => {
  const { qa } = await setup(page);
  qa.seedSession(completedSnapshot(), { title: "断流恢复" });
  let release;
  const closed = new Promise((resolve) => {
    release = resolve;
  });
  qa.scriptStream(QA_IDS.session, async ({ connection, snapshot }) => {
    if (connection === 1) {
      await closed;
      return `${sseFrame(null, "subscription_closed", {})}`;
    }
    return sseFrame(snapshot.throughSeq, "snapshot", snapshot);
  });
  await page.goto(`/qa/${QA_IDS.session}`);
  await expect(page.getByText("低通滤波保留低频成分，抑制高频噪声。")).toBeVisible();
  release();
  await expect(page.getByRole("button", { name: "重新连接" })).toBeVisible();
  await expect(page.getByText("低通滤波保留低频成分，抑制高频噪声。")).toBeVisible();
  await page.getByRole("button", { name: "重新连接" }).click();
  await expect
    .poll(() => qa.state.streamConnections.get(QA_IDS.session) ?? 0)
    .toBeGreaterThanOrEqual(2);
  await expect(page.getByText("低通滤波保留低频成分，抑制高频噪声。")).toBeVisible();
  await expect(page.getByText("正在加载会话…")).toHaveCount(0);
});

test("已建立流收到关闭事件且身份失效时清空私有会话", async ({ page }) => {
  const { account, qa } = await setup(page);
  qa.seedSession(completedSnapshot(), { title: "撤权关闭" });
  let release;
  const closed = new Promise((resolve) => {
    release = resolve;
  });
  qa.scriptStream(QA_IDS.session, async () => {
    await closed;
    return `${sseFrame(null, "subscription_closed", {})}`;
  });
  await page.goto(`/qa/${QA_IDS.session}`);
  await expect(page.getByText("低通滤波保留低频成分，抑制高频噪声。")).toBeVisible();
  account.state.signedInEmail = null;
  release();
  await expect(page.getByText("低通滤波保留低频成分，抑制高频噪声。")).toHaveCount(0);
  await expect(page).toHaveURL(/\/login\?redirect=/u);
  await expect(page.getByRole("heading", { name: "登录" })).toBeVisible();
  await page.waitForTimeout(200);
  await expect(page.getByText("低通滤波保留低频成分，抑制高频噪声。")).toHaveCount(0);
});

test("关闭事件后丢弃关闭前发出的旧会话响应", async ({ page }) => {
  const { account, qa } = await setup(page);
  qa.seedSession(
    completedSnapshot({
      sourceSummaries: [citation(QA_IDS.citation, QA_IDS.answer, { availability: "UNKNOWN" })],
    }),
    { title: "旧响应" },
  );
  let release;
  const closed = new Promise((resolve) => {
    release = resolve;
  });
  qa.scriptStream(QA_IDS.session, async () => {
    await closed;
    return sseFrame(null, "subscription_closed", {});
  });
  await page.goto(`/qa/${QA_IDS.session}`);
  await expect(page.getByText("低通滤波保留低频成分，抑制高频噪声。")).toBeVisible();
  const releaseGet = qa.holdGetSession();
  await page.getByRole("button", { name: "查看引用 1" }).click();
  await page.getByRole("button", { name: "重试检查" }).click();
  await expect
    .poll(
      () =>
        qa.state.requests.filter(
          (item) =>
            item.method === "GET" && item.pathname === `/api/v1/qa/sessions/${QA_IDS.session}`,
        ).length,
    )
    .toBeGreaterThanOrEqual(2);
  account.state.signedInEmail = null;
  release();
  await expect(page.getByText("低通滤波保留低频成分，抑制高频噪声。")).toHaveCount(0);
  releaseGet();
  await page.waitForTimeout(250);
  await expect(page.getByText("低通滤波保留低频成分，抑制高频噪声。")).toHaveCount(0);
  await expect(page.getByRole("button", { name: "查看引用 1" })).toHaveCount(0);
});

test("旧路径提问返回刷新视图时提示且不重发", async ({ page }) => {
  const { qa } = await setup(page);
  qa.seedSession(completedSnapshot(), { title: "旧路径提问" });
  await page.goto(`/qa/${QA_IDS.session}`);
  await expect(page.getByText("低通滤波保留低频成分，抑制高频噪声。")).toBeVisible();
  qa.seedSession(completedSnapshot({ historyRevision: "3", throughSeq: "3" }), {
    title: "旧路径提问",
  });
  await page.getByRole("textbox", { name: "输入问题" }).fill("旧路径追加");
  await page.getByRole("button", { name: "发送" }).click();
  await expect(page.getByText("会话已更新，本条问题已追加到最新记录。")).toBeVisible();
  await expect(page.getByText("旧路径追加").first()).toBeVisible();
  const generations = qa.state.requests.filter((item) => item.pathname.endsWith("/generations"));
  expect(generations).toHaveLength(1);
  expect(generations[0].body.base).toMatchObject({
    tailAnswerVersionId: QA_IDS.answer,
    historyRevision: "2",
  });
});

test("千条长历史仅挂载视口消息并滚动到最新", async ({ page }) => {
  const { qa } = await setup(page);
  const messages = [];
  for (let index = 0; index < 500; index += 1) {
    const suffix = String(index).padStart(12, "0");
    const questionId = `22222222-2222-4222-8222-${suffix}`;
    const previousId = `33333333-3333-4333-8333-${String(Math.max(index - 1, 0)).padStart(12, "0")}`;
    const answerId = `33333333-3333-4333-8333-${suffix}`;
    messages.push({
      messageId: questionId,
      parentMessageId: index === 0 ? null : previousId,
      role: "USER",
      text: `第 ${index + 1} 个问题`,
      attachments: [],
      createdAt: new Date().toISOString(),
    });
    messages.push({
      messageId: answerId,
      parentMessageId: questionId,
      role: "ASSISTANT",
      status: "COMPLETED",
      thinking: null,
      content: `第 ${index + 1} 个回答。`,
      queryTokenUsage: knownUsage(10, 5, 0),
      createdAt: new Date().toISOString(),
      endedAt: new Date().toISOString(),
    });
  }
  qa.seedSession(
    completedSnapshot({
      sessionId: QA_IDS.earlierSession,
      origin: { type: "DIRECT" },
      messages,
      tailAnswerVersionId: messages.at(-1).messageId,
      sourceSummaries: [],
      historyRevision: "1000",
      throughSeq: "1000",
    }),
    { title: "千条长历史" },
  );
  await page.goto(`/qa/${QA_IDS.earlierSession}`);
  await expect(page.getByText("第 500 个回答。")).toBeVisible();
  await expect(page.locator(".qa-message-slot [data-message-id]").first()).toBeVisible();
  const mounted = await page.locator(".qa-message-slot").count();
  expect(mounted).toBeGreaterThan(0);
  expect(mounted).toBeLessThan(80);
  const scroll = page.locator(".qa-message-scroll");
  await expect
    .poll(async () =>
      scroll.evaluate((element) => element.scrollHeight > element.clientHeight * 20),
    )
    .toBe(true);
});

test("新对话的输入框、附件提示与额度刷新不创建会话", async ({ page }) => {
  const { qa } = await setup(page);
  await page.goto("/qa");
  const editor = page.getByRole("textbox", { name: "输入问题" });
  await editor.focus();
  await expect(editor).toHaveCSS("outline-style", "none");
  const attach = page.getByRole("button", { name: "添加附件" });
  const hint = page.locator(".qa-attachment-hint");
  await expect(hint).toBeHidden();
  await attach.hover();
  await expect(hint).toBeVisible();
  await expect(hint).toContainText("最多 20 个，每个不超过 100 MiB");
  await expect(hint).toContainText("PDF、DOCX、PPTX、XLSX、TXT、MD、CSV、PNG、JPG、JPEG");
  await editor.focus();
  await page.mouse.move(0, 0);
  await page.keyboard.press("Shift+Tab");
  await expect(attach).toBeFocused();
  await expect(hint).toBeVisible();
  const chooser = page.waitForEvent("filechooser");
  await attach.click();
  expect((await chooser).isMultiple()).toBe(true);
  const refresh = page.getByRole("button", { name: "刷新额度" });
  await expect(refresh.locator("svg")).toBeVisible();
  const refreshed = page.waitForResponse("**/api/v1/account/llm-quota");
  await refresh.click();
  await refreshed;
  await page.getByRole("button", { name: /生成选项/ }).click();
  await expect(page.getByRole("slider")).toBeVisible();
  await expect(page.getByRole("switch", { name: "查询改写" })).not.toBeChecked();
  await editor.click();
  await expect(page.getByRole("group", { name: "生成选项" })).toBeHidden();
  expect(qa.state.requests.some((item) => item.method === "POST")).toBe(false);
});

test("课程和小节问答在首条消息前显示来源，刷新保留来源，新建问答清除来源", async ({ page }) => {
  const { qa } = await setup(page);
  const reading = createReadingDouble();
  await reading.attach(page);
  const course = READING_IDS.courseId;
  const section = READING_IDS.sections.concept;
  const welcome = page.locator(".qa-welcome");
  await page.goto(`/qa?courseId=${course}`);
  await expect(welcome).toContainText("课程问答");
  await expect(welcome.getByRole("heading")).toHaveText("数据结构示例课");
  await expect(page.locator(".qa-topbar-left > :first-child")).toHaveAccessibleName("返回课程");
  await expect(page.getByRole("link", { name: "返回课程" })).toHaveAttribute(
    "href",
    `/courses/${course}`,
  );
  await page.goto(`/qa?courseId=${course}&sectionId=${section}`);
  await expect(welcome).toContainText("小节问答");
  await expect(welcome.getByRole("heading")).toHaveText("1.2 第一个概念");
  await page.reload();
  await expect(welcome).toContainText("数据结构示例课");
  await expect(page.getByRole("link", { name: "返回小节" })).toHaveAttribute(
    "href",
    `/courses/${course}/sections/${section}`,
  );
  await page.getByRole("link", { name: "新建问答" }).click();
  await expect(welcome.getByRole("heading")).toHaveText("有什么可以帮你？");
  await expect(page.locator(".qa-origin-link")).toHaveCount(0);
  expect(qa.state.requests.some((item) => item.method === "POST")).toBe(false);
  expect(reading.visitCalls).toHaveLength(0);
});

test("资料问答校验所在小节和版本，首问只发送资料来源，后续采用会话标题", async ({ page }) => {
  const { qa } = await setup(page);
  const reading = createReadingDouble();
  await reading.attach(page);
  const courseId = READING_IDS.courseId;
  const sectionId = READING_IDS.sections.concept;
  const materialVersionId = READING_IDS.materialVersions.image;
  const entry = `/qa?courseId=${courseId}&sectionId=${sectionId}&materialVersionId=`;
  await page.goto(entry + READING_IDS.materialVersions.pdf);
  const welcome = page.locator(".qa-welcome");
  await expect(welcome).toContainText("暂时无法显示来源名称");
  await expect(page.getByRole("link", { name: "返回小节" })).toHaveCount(0);
  await page.setViewportSize({ width: 375, height: 740 });
  await page.goto(entry + materialVersionId);
  await expect(welcome.getByRole("heading")).toHaveText("示意图");
  await expect(welcome).toContainText("资料问答");
  await expect(welcome).toContainText("1.2 第一个概念");
  await expect(welcome).toContainText("数据结构示例课");
  await expect(page.getByRole("link", { name: "返回小节" })).toHaveAttribute(
    "href",
    `/courses/${courseId}/sections/${sectionId}`,
  );
  expect(reading.materialOpenRequests).toHaveLength(0);
  expect(reading.visitCalls).toHaveLength(0);
  expect(qa.state.requests.some((item) => item.method === "POST")).toBe(false);
  await page.getByRole("textbox", { name: "输入问题" }).fill("请解释图中的标记");
  await page.getByRole("button", { name: "发送", exact: true }).click();
  await expect(page.locator(".qa-topbar h1")).toHaveText("请解释图中的标记");
  await expect(page.locator(".qa-origin-line")).toContainText("示例资料");
  await expect(page.getByRole("link", { name: "返回小节" })).toHaveAttribute(
    "href",
    `/courses/${courseId}/sections/${sectionId}`,
  );
  expect(
    qa.state.requests.find(
      (item) => item.method === "POST" && item.pathname === "/api/v1/qa/sessions",
    ).body,
  ).toEqual({ origin: "MATERIAL", courseId, materialVersionId });
});
