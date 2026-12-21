import { expect, test } from "@playwright/test";
import { createAccountDouble } from "./support/fake-account-api.mjs";
import { createDiscoveryDouble } from "./support/fake-discovery-api.mjs";
import {
  QA_IDS,
  citation,
  completedSnapshot,
  contextUsage,
  createQaDouble,
  knownUsage,
  unknownUsage,
} from "./support/fake-qa-api.mjs";

async function setup(page, { email = "student@example.test" } = {}) {
  const account = createAccountDouble();
  account.signInAs(email);
  const discovery = createDiscoveryDouble({ empty: true });
  const qa = createQaDouble();
  await account.attach(page);
  await discovery.attach(page);
  await qa.attach(page);
  return { account, discovery, qa };
}

function sseFrame(id, event, data) {
  const lines = [];
  if (id !== null) lines.push(`id: ${id}`);
  lines.push(`event: ${event}`);
  lines.push(`data: ${JSON.stringify(data)}`);
  return `${lines.join("\n")}\n\n`;
}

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
  parts: [],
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
  expect(qa.state.requests.some((item) => item.method === "POST")).toBe(false);

  const input = page.getByRole("textbox", { name: "输入问题" });
  await input.fill("什么是低通滤波？");
  qa.failNextGeneration({
    status: 422,
    code: "QA_CONTEXT_LIMIT_EXCEEDED",
    message: "本轮输入超出模型上下文上限，请缩短输入或新建会话。",
  });
  await page.getByRole("button", { name: "发送" }).click();
  await expect(page.getByRole("alert").filter({ hasText: "本轮输入超出上下文上限" })).toBeVisible();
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
  });
});

test("渲染会话、引用面板、上下文圆环、编辑分支和重新生成", async ({ page }) => {
  const { qa } = await setup(page);
  await page.goto(`/qa/${QA_IDS.session}`);
  await expect(page.getByRole("heading", { name: "数据结构", level: 1 })).toBeVisible();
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
  await expect(page.getByRole("button", { name: "展开思考摘要" })).toBeVisible();
  await expect(page.getByText("先核对定义。")).toHaveCount(0);
  await page.getByRole("button", { name: "展开思考摘要" }).click();
  await expect(page.getByText("先核对定义。")).toBeVisible();
  await page.getByRole("button", { name: "收起思考摘要" }).click();
  await expect(page.getByText("先核对定义。")).toHaveCount(0);

  const ring = page.getByRole("button", { name: /上下文用量 15%/ });
  await ring.click();
  const tooltip = page.getByRole("tooltip");
  await expect(tooltip).toBeVisible();
  await expect(tooltip).toContainText("上下文窗口");
  await expect(tooltip).toContainText("已用 15%（剩余 85%）");
  await expect(tooltip).toContainText("18k / 120k tokens");
  await page.keyboard.press("Escape");

  await page.getByRole("button", { name: "查看引用 1" }).click();
  const citationPanel = page.getByRole("complementary", { name: "引用来源" });
  await expect(citationPanel).toBeVisible();
  await expect(citationPanel.getByRole("heading", { name: "信号与系统" })).toBeVisible();
  await expect(citationPanel.getByText("PAGE/p=3").first()).toBeVisible();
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
    [QA_IDS.answer]: completedSnapshot(),
  });
  await page.getByRole("button", { name: "上一版本" }).first().click();
  await expect(page.getByText("低通滤波保留低频成分，抑制高频噪声。")).toBeVisible();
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
        parts: [
          {
            partId: "99999999-9999-4999-8999-999999999994",
            kind: "GENERAL",
            markdown: "失败前已生成的片段。",
            citationIds: [],
          },
        ],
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
  qa.seedSession(archivedSnapshot, { title: "已归档会话" });
  await page.goto(`/qa/${QA_IDS.earlierSession}`);
  await expect(page.getByText("会话已归档，仅可继续阅读。").first()).toBeVisible();
  await expect(page.getByText(/引用的资料版本已更新或撤下/)).toBeVisible();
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

test("SSE 增量幂等、完成事件与游标缺口重连", async ({ page }) => {
  const { qa } = await setup(page);
  const queuedSnapshot = completedSnapshot({
    historyRevision: "10",
    throughSeq: "10",
    activeGeneration: { answerVersionId: QA_IDS.answer, state: "RUNNING" },
    messages: [
      userMessage(),
      assistantMessage({ status: "RUNNING", parts: [], endedAt: undefined }),
    ],
    sourceSummaries: [],
  });
  qa.seedSession(queuedSnapshot, { title: "流式会话" });
  qa.scriptStream(QA_IDS.session, () =>
    [
      sseFrame("10", "snapshot", queuedSnapshot),
      sseFrame("11", "delta", {
        answerVersionId: QA_IDS.answer,
        partId: "99999999-9999-4999-8999-999999999995",
        kind: "GENERAL",
        markdownAppend: "低通",
        citationIds: [],
      }),
      sseFrame("11", "delta", {
        answerVersionId: QA_IDS.answer,
        partId: "99999999-9999-4999-8999-999999999995",
        kind: "GENERAL",
        markdownAppend: "重复",
        citationIds: [],
      }),
      sseFrame("12", "delta", {
        answerVersionId: QA_IDS.answer,
        partId: "99999999-9999-4999-8999-999999999995",
        kind: "GENERAL",
        markdownAppend: "滤波。",
        citationIds: [],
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
  await expect(page.getByRole("button", { name: /上下文用量 18%/ })).toBeVisible();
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
    messages: [
      userMessage(),
      assistantMessage({ status: "RUNNING", parts: [], endedAt: undefined }),
    ],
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
        parts: [
          {
            partId: "99999999-9999-4999-8999-999999999996",
            kind: "GENERAL",
            markdown: "已恢复片段",
            citationIds: [],
          },
        ],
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
          partId: "99999999-9999-4999-8999-999999999999",
          kind: "GENERAL",
          markdownAppend: "不应应用",
          citationIds: [],
        }),
      ].join("");
    }
    return [
      sseFrame("12", "snapshot", recoveredSnapshot),
      sseFrame("13", "delta", {
        answerVersionId: QA_IDS.answer,
        partId: "99999999-9999-4999-8999-999999999996",
        kind: "GENERAL",
        markdownAppend: "继续。",
        citationIds: [],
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
  await page.getByRole("textbox", { name: "输入问题" }).fill("附件里是什么？");
  const release = qa.holdUpload();
  await page.locator("input[type=file]").setInputFiles({
    name: "notes.pdf",
    mimeType: "application/pdf",
    buffer: Buffer.from("sample pdf bytes"),
  });
  await expect(page.locator(".qa-upload-list").getByText("正在上传…")).toBeVisible();
  await expect(page.getByRole("button", { name: "附件上传中…" })).toBeDisabled();
  release();
  await expect(page.locator(".qa-selected-attachments")).toContainText("notes.pdf");
  await expect(page.getByRole("button", { name: "发送" })).toBeEnabled();
  await page.getByRole("button", { name: "发送" }).click();
  await expect(page.locator(".qa-message-attachments")).toContainText("notes.pdf");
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
        ],
      }),
      assistantMessage({ parts: [], queryTokenUsage: unknownUsage() }),
    ],
    sourceSummaries: [],
  });
  qa.seedSession(expiredSnapshot, { title: "过期附件" });
  await page.goto(`/qa/${QA_IDS.yesterdaySession}`);
  const expiredCard = page.locator(".qa-attachment-card.is-expired");
  await expect(expiredCard).toContainText("文件已过期");
  await expect(expiredCard.getByRole("button", { name: "打开" })).toHaveCount(0);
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
      parts: [
        {
          partId: `99999999-9999-4999-8999-4${String(index).padStart(11, "0")}`,
          kind: "GENERAL",
          markdown: `第 ${index + 1} 个回答，包含一段用于撑开页面高度的说明文本。`,
          citationIds: [],
        },
      ],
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
  await expect(page.getByText("正在确认登录状态…")).toBeVisible();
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
  await page.getByRole("button", { name: "重试" }).click();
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
      parts: [
        {
          partId: `99999999-9999-4999-8999-${suffix}`,
          kind: "GENERAL",
          markdown: `第 ${index + 1} 个回答。`,
          citationIds: [],
        },
      ],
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
