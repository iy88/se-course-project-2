import { mkdirSync } from "node:fs";
import { resolve } from "node:path";
import { expect, test } from "@playwright/test";
import { createAccountDouble } from "./support/fake-account-api.mjs";
import { createDiscoveryDouble } from "./support/fake-discovery-api.mjs";
import {
  QA_IDS,
  completedSnapshot,
  contextUsage,
  createQaDouble,
  unknownUsage,
} from "./support/fake-qa-api.mjs";

// Review evidence only: the PNG files stay in the git-ignored test-results directory.
const outputDirectory = resolve("test-results", "screens");
const desktop = { width: 1280, height: 800 };
const narrow = { width: 390, height: 844 };
const short = { width: 390, height: 600 };

async function capture(page, name, viewport = desktop, fullPage = true) {
  mkdirSync(outputDirectory, { recursive: true });
  await page.setViewportSize(viewport);
  await page.screenshot({
    path: resolve(outputDirectory, `${name}.png`),
    fullPage,
    animations: "disabled",
  });
}

test.beforeEach(async ({ page }) => {
  const discovery = createDiscoveryDouble();
  await discovery.attach(page);
});

async function attachQaScreenshotDoubles(page) {
  const account = createAccountDouble();
  account.signInAs("student@example.test");
  const qa = createQaDouble();
  await account.attach(page);
  await qa.attach(page);
  return qa;
}

test("captures the QA new session and conversation states", async ({ page }) => {
  const qa = await attachQaScreenshotDoubles(page);

  await page.goto("/qa");
  await expect(page.getByRole("heading", { name: "有什么可以帮你？" })).toBeVisible();
  await expect(page.locator(".qa-history-item")).toHaveCount(3);
  await capture(page, "50-qa-new-session");
  await capture(page, "51-qa-new-session-mobile", narrow);

  await page.setViewportSize(desktop);
  await page
    .getByRole("textbox", { name: "输入问题" })
    .fill("请解释低通滤波器的截止频率如何确定。");
  qa.failNextGeneration({
    status: 422,
    code: "QA_CONTEXT_LIMIT_EXCEEDED",
    message: "本轮输入超出模型上下文上限，请缩短输入或新建会话。",
  });
  await page.getByRole("button", { name: "发送" }).click();
  await expect(page.getByRole("alert").filter({ hasText: "本轮输入超出上下文上限" })).toBeVisible();
  await capture(page, "52-qa-context-limit");

  await page.goto(`/qa/${QA_IDS.session}`);
  await expect(page.getByText("低通滤波保留低频成分，抑制高频噪声。")).toBeVisible();
  await capture(page, "53-qa-conversation");
  await page.getByRole("button", { name: "展开模型思考" }).click();
  await expect(page.getByText("先核对定义。")).toBeVisible();
  await capture(page, "54-qa-reasoning-expanded");
  await page.getByRole("button", { name: "查看引用 1" }).click();
  await expect(page.getByRole("complementary", { name: "引用来源" })).toBeVisible();
  await capture(page, "55-qa-citation-panel");
  await page.getByRole("button", { name: "反馈引用" }).click();
  await expect(page.getByRole("dialog", { name: "反馈" })).toBeVisible();
  await capture(page, "56-qa-feedback");
  await page
    .getByRole("dialog", { name: "反馈" })
    .getByRole("button", { name: "关闭反馈" })
    .click();
});

test("captures generation options before the first desktop question", async ({ page }) => {
  await attachQaScreenshotDoubles(page);
  await page.goto("/qa");
  await page.getByRole("button", { name: "生成选项，思考强度中" }).click();
  await expect(page.getByRole("slider", { name: "思考强度" })).toHaveAttribute(
    "aria-valuetext",
    "中",
  );
  await page.mouse.move(0, 0);
  await capture(page, "71-qa-generation-options-desktop");
});

test.describe("mobile generation options", () => {
  test.use({ isMobile: true, hasTouch: true, viewport: narrow });

  test("captures selected generation options before the first mobile question", async ({
    page,
  }) => {
    await attachQaScreenshotDoubles(page);
    await page.goto("/qa");
    await page.getByRole("button", { name: "生成选项，思考强度中" }).tap();
    await page.getByRole("switch", { name: "查询改写" }).tap();
    await page.getByRole("button", { name: "高", exact: true }).tap();
    await expect(page.getByRole("slider", { name: "思考强度" })).toHaveAttribute(
      "aria-valuetext",
      "高",
    );
    await capture(page, "72-qa-generation-options-mobile", narrow, false);
  });
});

test("captures the context input limit with thinking off", async ({ page }) => {
  const qa = await attachQaScreenshotDoubles(page);
  qa.seedSession(
    completedSnapshot({
      contextUsage: {
        ...contextUsage(),
        contextLimitTokens: 256000,
        nonThinkingInputLimitTokens: 240000,
      },
    }),
  );
  await page.goto(`/qa/${QA_IDS.session}`);
  await page.getByRole("button", { name: "生成选项，思考强度中" }).click();
  await page.getByRole("button", { name: "关闭", exact: true }).click();
  await page.getByRole("button", { name: /上下文用量 8%/ }).click();
  await expect(page.getByRole("tooltip")).toContainText("18k / 240k tokens");
  await capture(page, "73-qa-context-limit-thinking-off");
});

test("captures QA branch, failure, archive and attachment states", async ({ page }) => {
  const qa = await attachQaScreenshotDoubles(page);
  qa.seedSession(qa.branchSnapshot(), { title: "编辑后的提问" });
  await page.goto(`/qa/${QA_IDS.session}`);
  await expect(page.getByText("修改后的回答：低通滤波用于保留低频信号。")).toBeVisible();
  await capture(page, "57-qa-branch");

  const failedSnapshot = completedSnapshot({
    sessionId: QA_IDS.yesterdaySession,
    origin: { type: "DIRECT" },
    historyRevision: "4",
    throughSeq: "4",
    messages: [
      {
        messageId: QA_IDS.question,
        parentMessageId: null,
        role: "USER",
        text: "为什么采样定理要求两倍带宽？",
        attachments: [],
        createdAt: new Date().toISOString(),
      },
      {
        messageId: QA_IDS.answer,
        parentMessageId: QA_IDS.question,
        role: "ASSISTANT",
        status: "FAILED",
        failureCode: "MODEL_FAILURE",
        thinking: null,
        content: "采样前需要先抗混叠滤波，否则高频分量会混叠到低频。",
        queryTokenUsage: unknownUsage(),
        createdAt: new Date().toISOString(),
        endedAt: new Date().toISOString(),
      },
    ],
    sourceSummaries: [],
  });
  qa.seedSession(failedSnapshot, { title: "失败回答" });
  await page.goto(`/qa/${QA_IDS.yesterdaySession}`);
  await expect(page.getByText("采样前需要先抗混叠滤波，否则高频分量会混叠到低频。")).toBeVisible();
  const failureBox = page.locator(".qa-failure-box");
  await expect(failureBox).toContainText("回答生成失败，请稍后重试。");
  await expect(failureBox).not.toContainText("MODEL_FAILURE");
  await expect(failureBox.getByRole("button", { name: "重试" })).toBeVisible();
  await expect(page.getByRole("button", { name: "重新生成" })).toHaveCount(0);
  await capture(page, "58-qa-failed-answer");
  await page.getByRole("button", { name: "重试" }).click();
  await expect(page.getByText("正在生成回答…")).toBeVisible();
  await capture(page, "59-qa-generating");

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
  await capture(page, "60-qa-archived");
  await capture(page, "60-qa-archived-mobile", narrow);
  await page.setViewportSize(desktop);
  await page.getByRole("button", { name: "查看引用 1" }).click();
  const archivedCitation = page.getByRole("complementary", { name: "引用来源" });
  await expect(archivedCitation).toBeVisible();
  await expect(archivedCitation.getByRole("button", { name: "反馈引用" })).toHaveCount(0);
  await capture(page, "66-qa-archived-citation");
});

test("captures an image attached before the first question", async ({ page }) => {
  await attachQaScreenshotDoubles(page);
  await page.goto("/qa");
  const image = await page.getByRole("heading", { name: "有什么可以帮你？" }).screenshot();
  await page.getByRole("textbox", { name: "输入问题" }).fill("图中的标题是什么？");
  await page.locator("input[type=file]").setInputFiles({
    name: "标题.png",
    mimeType: "image/png",
    buffer: image,
  });
  await expect(page.locator(".qa-selected-attachments")).toContainText("标题.png");
  await capture(page, "70-qa-image-upload");
});

test("captures QA attachment error and expired states", async ({ page }) => {
  const qa = await attachQaScreenshotDoubles(page);
  await page.goto("/qa");
  await page.getByRole("textbox", { name: "输入问题" }).fill("附件里是什么？");
  qa.failNextUpload();
  await page.locator("input[type=file]").setInputFiles({
    name: "notes.pdf",
    mimeType: "application/pdf",
    buffer: Buffer.from("sample pdf bytes"),
  });
  await expect(page.getByText("附件服务暂不可用，请稍后重试。")).toBeVisible();
  await capture(page, "61-qa-attachment-error");

  const expiredSnapshot = completedSnapshot({
    sessionId: QA_IDS.yesterdaySession,
    origin: { type: "DIRECT" },
    messages: [
      {
        messageId: QA_IDS.question,
        parentMessageId: null,
        role: "USER",
        text: "总结这份过期附件",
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
        createdAt: new Date().toISOString(),
      },
      {
        messageId: QA_IDS.answer,
        parentMessageId: QA_IDS.question,
        role: "ASSISTANT",
        status: "COMPLETED",
        thinking: null,
        content: "附件已过期，无法读取其中的内容。",
        queryTokenUsage: unknownUsage(),
        createdAt: new Date().toISOString(),
        endedAt: new Date().toISOString(),
      },
    ],
    sourceSummaries: [],
  });
  qa.seedSession(expiredSnapshot, { title: "过期附件" });
  await page.goto(`/qa/${QA_IDS.yesterdaySession}`);
  await expect(page.locator(".qa-attachment-card.is-expired")).toContainText("文件已过期");
  await capture(page, "62-qa-expired-attachment");
});

test("captures QA mobile workspace states", async ({ page }) => {
  const qa = await attachQaScreenshotDoubles(page);
  qa.seedSession(completedSnapshot(), { title: "解释低通滤波" });
  await page.setViewportSize(narrow);
  await page.goto(`/qa/${QA_IDS.session}`);
  await expect(page.getByText("低通滤波保留低频成分，抑制高频噪声。")).toBeVisible();
  await capture(page, "63-qa-conversation-mobile", narrow, false);
  await page.getByRole("button", { name: "打开历史会话" }).click();
  await expect(page.locator(".qa-sidebar")).toHaveClass(/is-open/);
  await expect(page.getByRole("progressbar", { name: "5 小时已结算额度" })).toBeInViewport();
  await expect(page.getByRole("progressbar", { name: "7 天已结算额度" })).toBeInViewport();
  await capture(page, "64-qa-history-drawer-mobile", narrow, false);
  await page.keyboard.press("Escape");
  await page.getByRole("button", { name: "查看引用 1" }).click();
  await expect(page.locator(".qa-citation-panel")).toBeVisible();
  await capture(page, "65-qa-citation-drawer-mobile", narrow, false);
  await page.keyboard.press("Escape");
  await page.setViewportSize(short);
  await page.getByRole("button", { name: "打开历史会话" }).click();
  await expect(page.locator(".qa-sidebar")).toHaveClass(/is-open/);
  await page.locator(".qa-sidebar").evaluate((element) => {
    element.scrollTop = element.scrollHeight;
  });
  await expect(page.getByRole("progressbar", { name: "7 天已结算额度" })).toBeInViewport();
  await capture(page, "69-qa-history-drawer-short-mobile", short, false);
});

test("captures QA stream-closed recovery entry", async ({ page }) => {
  const qa = await attachQaScreenshotDoubles(page);
  qa.seedSession(completedSnapshot(), { title: "解释低通滤波" });
  let release;
  const closed = new Promise((resolve) => {
    release = resolve;
  });
  qa.scriptStream(QA_IDS.session, async ({ connection, snapshot }) => {
    if (connection === 1) {
      await closed;
      return "event: subscription_closed\ndata: {}\n\n";
    }
    return `id: ${snapshot.throughSeq}\nevent: snapshot\ndata: ${JSON.stringify(snapshot)}\n\n`;
  });
  await page.goto(`/qa/${QA_IDS.session}`);
  await expect(page.getByText("低通滤波保留低频成分，抑制高频噪声。")).toBeVisible();
  release();
  await expect(page.getByRole("button", { name: "重新连接" })).toBeVisible();
  await capture(page, "67-qa-stream-reconnected");
});

test("captures QA streaming answer state", async ({ page }) => {
  const qa = await attachQaScreenshotDoubles(page);
  const now = new Date().toISOString();
  qa.seedSession(
    completedSnapshot({
      activeGeneration: { answerVersionId: QA_IDS.answer, state: "RUNNING" },
      messages: [
        {
          messageId: QA_IDS.question,
          parentMessageId: null,
          role: "USER",
          text: "解释低通滤波",
          attachments: [],
          createdAt: now,
        },
        {
          messageId: QA_IDS.answer,
          parentMessageId: QA_IDS.question,
          role: "ASSISTANT",
          status: "RUNNING",
          thinking: null,
          content: "低通滤波会保留低频成分，抑制高频噪声，",
          queryTokenUsage: unknownUsage(),
          createdAt: now,
        },
      ],
      sourceSummaries: [],
    }),
    { title: "流式回答" },
  );
  await page.goto(`/qa/${QA_IDS.session}`);
  await expect(page.getByText("正在生成回答…")).toBeVisible();
  await expect(page.getByText("低通滤波会保留低频成分，抑制高频噪声，")).toBeVisible();
  await capture(page, "68-qa-streaming");
});
