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
  sseFrame,
  unknownUsage,
} from "./support/fake-qa-api.mjs";

const observationChartPath =
  "../../../backend/maintenance/src/main/resources/demo/qa/observation-chart.png";

async function setupProductionQa(page, snapshot = completedSnapshot(), title = "解释低通滤波") {
  const account = createAccountDouble();
  account.signInAs("student@example.test");
  const discovery = createDiscoveryDouble({ empty: true });
  const qa = createQaDouble();
  qa.seedSession(snapshot, { title });
  await account.attach(page);
  await discovery.attach(page);
  await qa.attach(page);
  return { account, discovery, qa };
}

test("production /qa routes mount real workspace, citation and quota components with per-open visitId", async ({
  page,
  context,
}) => {
  const snapshot = completedSnapshot({
    sourceSummaries: [
      citation(QA_IDS.citation, QA_IDS.answer, {
        titleSnapshot: "p=3 信号与系统",
        locators: [{ unitRef: "p=3", start: null, end: null }],
      }),
    ],
  });
  const { qa } = await setupProductionQa(page, snapshot);
  await page.goto(`/qa/${QA_IDS.session}`);

  await expect(page.getByText("低通滤波保留低频成分，抑制高频噪声。")).toBeVisible();
  await page.reload();
  await expect(page).toHaveURL(new RegExp(`/qa/${QA_IDS.session}$`));
  await expect(page.getByText("低通滤波保留低频成分，抑制高频噪声。")).toBeVisible();
  await expect(page.getByRole("region", { name: "模型调用额度" })).toBeVisible();

  await page.getByRole("button", { name: "查看引用 1" }).click();
  const panel = page.locator("aside.qa-citation-panel");
  await expect(panel).toBeVisible();
  await expect(panel.getByText("第 3 页", { exact: true })).toBeVisible();
  await expect(panel.getByRole("heading", { name: "信号与系统", exact: true })).toBeVisible();
  await expect(panel.getByText("可打开", { exact: true })).toBeVisible();
  await expect(panel.locator(".qa-citation-note")).toHaveCount(0);
  await expect(panel.locator("dd[title]")).toHaveCount(0);
  await expect(panel).not.toContainText("p=3");
  await expect(page.locator(".qa-basis-change")).not.toContainText("p=3");

  const openLink = panel.getByRole("link", { name: "打开资料" });
  const initialHrefVisit = new URL(
    (await openLink.getAttribute("href")) ?? "",
    "http://local.test",
  ).searchParams.get("visitId");
  const openPath = `/api/v1/qa/sessions/${QA_IDS.session}/answers/${QA_IDS.answer}/citations/${QA_IDS.citation}/open`;
  const visitIds = [];
  for (let index = 0; index < 2; index++) {
    const responsePromise = context.waitForEvent("response", {
      predicate: (response) => {
        const url = new URL(response.url());
        return url.pathname === openPath && url.searchParams.has("visitId");
      },
    });
    const [popup] = await Promise.all([page.waitForEvent("popup"), openLink.click()]);
    const response = await responsePromise;
    const visitId = new URL(response.url()).searchParams.get("visitId");
    expect(response.status()).toBe(200);
    expect(response.headers()["content-type"]).toContain("text/html");
    await expect(popup).toHaveTitle("citation-opened");
    await expect(popup.locator("body")).toContainText("citation opened");
    expect(popup.url()).toBe(response.url());
    visitIds.push(visitId);
    await popup.close();
  }
  const openedRequests = qa.state.requests.filter(
    (item) => item.method === "GET" && item.pathname === openPath,
  );
  expect(openedRequests.map((item) => item.query.visitId)).toEqual(visitIds);
  expect(visitIds[0]).toMatch(/^[0-9a-f-]{36}$/u);
  expect(visitIds[1]).toMatch(/^[0-9a-f-]{36}$/u);
  expect(visitIds[0]).not.toBe(visitIds[1]);
  expect(visitIds[0]).not.toBe(initialHrefVisit);

  await page.goto("/qa");
  await expect(page.getByRole("form", { name: "提问输入区" })).toBeVisible();
});

for (const [availability, note] of [
  ["UNAVAILABLE", "资料当前已不可打开，回答与引用记录仍然保留。"],
  ["UNKNOWN", "暂时无法确认资料是否可打开，可稍后重试。"],
]) {
  test(`引用状态为 ${availability} 时保留原因提示`, async ({ page }) => {
    const snapshot = completedSnapshot({
      sourceSummaries: [citation(QA_IDS.citation, QA_IDS.answer, { availability })],
    });
    await setupProductionQa(page, snapshot);
    await page.goto(`/qa/${QA_IDS.session}`);
    await page.getByRole("button", { name: "查看引用 1" }).click();
    const panel = page.locator("aside.qa-citation-panel");
    await expect(panel.getByText(note)).toBeVisible();
    await expect(panel.getByRole("link", { name: "打开资料" })).toHaveCount(0);
  });
}

test("mobile citation drawer sits above backdrop and feedback/open actions are clickable", async ({
  page,
}) => {
  await page.setViewportSize({ width: 390, height: 844 });
  await setupProductionQa(page);

  await page.goto(`/qa/${QA_IDS.session}`);
  await page.getByRole("button", { name: "查看引用 1" }).click();
  const panel = page.locator("aside.qa-citation-panel");
  await expect(panel).toBeVisible();

  const panelBox = await panel.boundingBox();
  expect(panelBox).not.toBeNull();
  expect(panelBox.y + panelBox.height).toBeLessThanOrEqual(844);

  const feedbackButton = panel.getByRole("button", { name: "反馈引用" });
  const buttonBox = await feedbackButton.boundingBox();
  expect(buttonBox).not.toBeNull();
  const hitTag = await page.evaluate(
    ({ x, y }) => {
      const el = document.elementFromPoint(x, y);
      return el ? { tag: el.tagName, cls: el.getAttribute("class") ?? "" } : null;
    },
    { x: buttonBox.x + buttonBox.width / 2, y: buttonBox.y + buttonBox.height / 2 },
  );
  expect(hitTag?.tag).toBe("BUTTON");

  await feedbackButton.click();
  const dialog = page.getByRole("dialog", { name: "反馈" });
  await expect(dialog).toBeVisible();
  await dialog.getByRole("button", { name: "关闭反馈" }).click();
  await expect(dialog).toHaveCount(0);

  await panel.getByRole("button", { name: "关闭引用面板" }).click();
  await expect(panel).toHaveCount(0);
});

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

for (const [scope, hasCourseEvidence, hasFile] of [
  ["course", true, false],
  ["general", false, false],
  ["uncited", false, true],
  ["both", true, true],
]) {
  test(`实时终态和历史快照按实际依据显示 ${scope}`, async ({ page }) => {
    const answerVersionId = QA_IDS.answer;
    const content = "低通滤波保留低频信号。";
    const sourceSummaries = hasFile
      ? [citation(QA_IDS.citation, answerVersionId, { ordinal: 1 })]
      : [];
    const snapshot = completedSnapshot({
      historyRevision: "10",
      throughSeq: "10",
      activeGeneration: { answerVersionId, state: "RUNNING" },
      messages: [userMessage(), assistantMessage({ status: "RUNNING", endedAt: undefined })],
      sourceSummaries: [],
    });
    const { qa } = await setupProductionQa(page, snapshot);
    qa.scriptStream(QA_IDS.session, ({ connection }) =>
      connection === 1
        ? [
            sseFrame("10", "snapshot", snapshot),
            sseFrame("11", "sources", {
              answerVersionId,
              hasCourseEvidence,
              basisChanged: false,
              addedVersionIds: [],
              removedVersionIds: [],
              sourceSummaries,
            }),
            sseFrame("12", "delta", { answerVersionId, channel: "CONTENT", textAppend: content }),
            sseFrame("13", "completed", {
              answerVersionId,
              state: "COMPLETED",
              historyRevision: "12",
              finalCitations: [],
              queryTokenUsage: knownUsage(30, 12, 4),
            }),
          ].join("")
        : new Promise(() => {}),
    );
    qa.seedSession(
      completedSnapshot({
        sessionId: QA_IDS.earlierSession,
        messages: [userMessage(), assistantMessage({ content, hasCourseEvidence })],
        sourceSummaries,
      }),
      { title: "历史依据" },
    );
    for (const id of [QA_IDS.session, QA_IDS.earlierSession]) {
      await page.goto(`/qa/${id}`);
      await expect(page.locator(".qa-answer-body")).toHaveAttribute("data-answer-scope", scope);
      await expect(page.getByRole("button", { name: /查看引用/ })).toHaveCount(0);
      await expect(page.getByText(/通用知识补充，无课程资料支持/)).toHaveCount(
        scope === "general" ? 1 : 0,
      );
    }
  });
}

function scriptDualChannelStream(qa, snapshot, citationOne, citationThree, content) {
  qa.scriptStream(QA_IDS.session, ({ connection }) =>
    connection === 1
      ? [
          sseFrame("10", "snapshot", snapshot),
          sseFrame("11", "sources", {
            answerVersionId: QA_IDS.answer,
            basisChanged: true,
            addedVersionIds: [citationOne.materialVersionId, citationThree.materialVersionId],
            removedVersionIds: [],
            sourceSummaries: [citationOne, citationThree],
          }),
          sseFrame("12", "delta", {
            answerVersionId: QA_IDS.answer,
            channel: "THINKING",
            textAppend: "原始思考\r\n保留 空格 ",
          }),
          sseFrame("13", "delta", {
            answerVersionId: QA_IDS.answer,
            channel: "CONTENT",
            textAppend: "频谱分解见课程讲义 [ci",
          }),
          sseFrame("14", "delta", {
            answerVersionId: QA_IDS.answer,
            channel: "THINKING",
            textAppend: "继续推理。",
          }),
          sseFrame("15", "delta", {
            answerVersionId: QA_IDS.answer,
            channel: "CONTENT",
            textAppend: content.slice("频谱分解见课程讲义 [ci".length),
          }),
          sseFrame("15", "delta", {
            answerVersionId: QA_IDS.answer,
            channel: "CONTENT",
            textAppend: "不应重复",
          }),
          sseFrame("16", "completed", {
            answerVersionId: QA_IDS.answer,
            state: "COMPLETED",
            historyRevision: "12",
            finalCitations: [citationThree],
            queryTokenUsage: knownUsage(30, 12, 4),
            contextUsage: contextUsage(22000, 120000),
          }),
        ].join("")
      : new Promise(() => {}),
  );
}

test("production stream keeps raw dual channels, sparse citations, basis changes and closed terminals", async ({
  page,
  context,
}) => {
  await context.grantPermissions(["clipboard-read", "clipboard-write"]);
  const snapshot = completedSnapshot({
    historyRevision: "10",
    throughSeq: "10",
    activeGeneration: { answerVersionId: QA_IDS.answer, state: "RUNNING" },
    messages: [userMessage(), assistantMessage({ status: "RUNNING", endedAt: undefined })],
    sourceSummaries: [],
  });
  const citationOne = citation(QA_IDS.citation, QA_IDS.answer, {
    ordinal: 1,
    titleSnapshot: "p=10 信号与系统",
    locators: [{ unitRef: "p=1", start: null, end: null }],
  });
  const citationThree = citation(QA_IDS.citation2, QA_IDS.answer, {
    ordinal: 3,
    titleSnapshot: "sheet=1&cell=A5 数字信号处理",
    locators: [{ unitRef: "sheet=1&cell=A5", start: null, end: null }],
  });
  const content =
    "频谱分解见课程讲义 [cite:3]。\n\n```text\n[cite:1]\n```\r\n行内 [cite:1] 不激活。\n[cite:9]\n[cite:1]";
  const { qa } = await setupProductionQa(page, snapshot);
  scriptDualChannelStream(qa, snapshot, citationOne, citationThree, content);
  await page.goto(`/qa/${QA_IDS.session}`);

  await expect(page.getByText("频谱分解见课程讲义。")).toBeVisible();
  await expect(page.getByText("不应重复")).toHaveCount(0);
  await expect(page.getByRole("button", { name: "查看引用 3" })).toBeVisible();
  await expect(page.getByRole("button", { name: "查看引用 1" })).toBeVisible();
  await expect(page.getByRole("button", { name: "查看引用 9" })).toHaveCount(0);
  await expect(page.getByText("行内 [cite:1] 不激活。")).toBeVisible();
  await expect(page.getByText("[cite:9]", { exact: true })).toBeVisible();
  await expect(page.locator(".qa-basis-change")).toContainText("新增依据");
  await expect(page.locator(".qa-basis-change")).toContainText("信号与系统");
  await expect(page.locator(".qa-scope-notice")).toContainText("标注引用处可查阅资料原文");

  await expect(page.getByRole("button", { name: "展开模型思考" })).toBeVisible();
  await expect(page.getByText(/原始思考/)).toHaveCount(0);
  await page.getByRole("button", { name: "展开模型思考" }).click();
  await expect(page.getByText(/原始思考/)).toContainText("继续推理。");
  await page.getByRole("button", { name: "收起模型思考" }).click();
  await expect(page.getByText(/原始思考/)).toHaveCount(0);
  await page.getByRole("button", { name: "展开模型思考" }).click();
  await page.getByRole("button", { name: "查看引用 3" }).click();
  const panel = page.locator("aside.qa-citation-panel");
  await expect(panel.getByRole("heading", { name: "数字信号处理", exact: true })).toBeVisible();
  await expect(panel).toContainText("工作表 1 · 单元格 A5");
  await expect(panel).not.toContainText("sheet=");
  await expect(page.locator(".qa-basis-change")).not.toContainText("sheet=");
  await expect(panel).toContainText("p=10 信号与系统");
  await expect(panel.locator(".qa-citation-list-item")).toHaveCount(2);
  await expect(panel.locator(".qa-citation-list-item").nth(0)).toContainText("[1]");
  await expect(panel.locator(".qa-citation-list-item").nth(1)).toContainText("[3]");
  await page.getByRole("button", { name: "查看引用 1" }).click();
  await expect(panel).toContainText("信号与系统");
  await page.getByRole("button", { name: "关闭引用面板" }).click();
  await expect(page.getByText(/原始思考/)).toContainText("继续推理。");

  await page.getByRole("button", { name: "复制" }).click();
  const copied = await page.evaluate(() => navigator.clipboard.readText());
  expect(copied).toBe(content);
  expect(copied).not.toContain("原始思考");
  expect(copied).not.toContain("通用知识补充");
});

test("general and mixed answers show scope notices and thinking null stays hidden", async ({
  page,
}) => {
  const general = completedSnapshot({
    sessionId: QA_IDS.yesterdaySession,
    origin: { type: "DIRECT" },
    messages: [
      userMessage(),
      assistantMessage({ content: "通用说明，无课程资料支持。", hasCourseEvidence: false }),
    ],
    sourceSummaries: [],
  });
  const mixed = completedSnapshot({
    sessionId: QA_IDS.earlierSession,
    origin: { type: "DIRECT" },
    messages: [
      userMessage(),
      assistantMessage({ content: "有依据的说明。\n[cite:1]\n\n补充通用说明。", thinking: null }),
    ],
    sourceSummaries: [citation(QA_IDS.citation, QA_IDS.answer, { ordinal: 1 })],
  });
  const { qa } = await setupProductionQa(page, general);
  qa.seedSession(mixed, { title: "混合回答" });
  await page.goto(`/qa/${QA_IDS.yesterdaySession}`);
  await expect(page.getByText("通用知识补充，无课程资料支持。")).toBeVisible();
  await expect(page.getByRole("button", { name: /模型思考/ })).toHaveCount(0);

  await page.goto(`/qa/${QA_IDS.earlierSession}`);
  await expect(page.locator(".qa-scope-notice")).toContainText(
    "标注引用处可查阅资料原文，其余内容可能来自课程正文或通用知识。",
  );
  await expect(page.getByRole("button", { name: "查看引用 1" })).toBeVisible();
});

test("attachment retry reuses logical request and replays confirmation before another PUT", async ({
  page,
}) => {
  const { qa } = await setupProductionQa(page);
  await page.goto("/qa");
  await page.getByRole("textbox", { name: "输入问题" }).fill("附件里是什么？");
  qa.failNextConfirm(503);
  const release = qa.holdUpload();
  await page.locator("input[type=file]").setInputFiles({
    name: "notes.pdf",
    mimeType: "application/pdf",
    buffer: Buffer.from("sample pdf bytes"),
  });
  await expect(page.locator(".qa-upload-item progress")).toBeVisible();
  release();
  await expect(page.locator(".qa-upload-item.is-error")).toBeVisible();
  expect(qa.state.confirmRequests).toHaveLength(1);
  await page.locator(".qa-upload-item").getByRole("button", { name: "重试" }).click();
  await expect(page.getByRole("link", { name: "打开附件 notes.pdf" })).toBeVisible();
  expect(qa.state.confirmRequests).toHaveLength(2);
  const beginCount = qa.state.requests.filter(
    (item) => item.method === "POST" && item.pathname.endsWith("/attachments/uploads"),
  ).length;
  expect(beginCount).toBe(1);

  qa.failNextPut(409, "FileAlreadyExists");
  await page.locator("input[type=file]").setInputFiles({
    name: "second.pdf",
    mimeType: "application/pdf",
    buffer: Buffer.from("second sample pdf bytes"),
  });
  await expect(page.locator(".qa-upload-item.is-error")).toBeVisible();
  await page.locator(".qa-upload-item").getByRole("button", { name: "重试" }).click();
  await expect(page.getByRole("link", { name: "打开附件 second.pdf" })).toBeVisible();
  expect(
    qa.state.requests.filter(
      (item) => item.method === "POST" && item.pathname.endsWith("/attachments/uploads"),
    ).length,
  ).toBe(2);
  expect(qa.state.putRequests.length).toBe(3);
});

const attachmentFileTypes = [
  ["pdf", "application/pdf"],
  ["docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document"],
  ["pptx", "application/vnd.openxmlformats-officedocument.presentationml.presentation"],
  ["xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"],
  ["txt", "text/plain"],
  ["md", "text/markdown"],
  ["csv", "text/csv"],
  ["png", "image/png"],
  ["jpg", "image/jpeg"],
  ["jpeg", "image/jpeg"],
];

test("all attachment cards use confirmation and history expiry independently of the upload ticket", async ({
  page,
}) => {
  const { qa } = await setupProductionQa(page);
  const oneDay = new Date(Date.now() + 86_400_000).toISOString();
  const oneWeek = new Date(Date.now() + 7 * 86_400_000).toISOString();
  const files = attachmentFileTypes.flatMap(([extension, mimeType]) =>
    [
      { name: `dated.${extension}`, expiresAt: extension === "pdf" ? oneDay : oneWeek },
      { name: `undated.${extension}`, expiresAt: null },
    ].map(({ name, expiresAt }) => ({ name, mimeType, expiresAt })),
  );
  for (const { name, expiresAt } of files) {
    qa.state.attachmentExpiryByFilename.set(name, expiresAt);
  }
  await page.route("**/attachments/*/open", (route) =>
    route.fulfill({
      contentType: "image/png",
      path: observationChartPath,
    }),
  );
  await page.goto("/qa");
  await page.getByRole("textbox", { name: "输入问题" }).fill("比较附件内容");
  const uploads = files.map(({ name, mimeType }) => ({
    name,
    mimeType,
    buffer: Buffer.from(`example ${name}`),
  }));
  await page.locator("input[type=file]").setInputFiles(uploads);

  async function expectExpiry(container, name, expiresAt) {
    const card = container.getByRole("article", { name: `附件 ${name}` });
    const link = card.getByRole("link", { name: `打开附件 ${name}` });
    await expect(link).toBeVisible();
    if (container === selected) {
      await expect(card).not.toContainText("有效期至");
      if (expiresAt) {
        const date = new Date(expiresAt);
        const pad = (value) => String(value).padStart(2, "0");
        const hint = `有效期至 ${pad(date.getMonth() + 1)}/${pad(date.getDate())} ${pad(date.getHours())}:${pad(date.getMinutes())}`;
        await expect(card).toHaveAttribute("title", hint);
        await expect(link).toHaveAccessibleDescription(hint);
      } else {
        await expect(card).not.toHaveAttribute("title");
        await expect(link).toHaveAttribute("title", name);
      }
    } else if (expiresAt) {
      await expect(card.getByText(/有效期至/)).toHaveAttribute("title", expiresAt);
    } else {
      await expect(card.getByText(/有效期至|文件已过期/)).toHaveCount(0);
    }
  }

  const selected = page.locator(".qa-selected-attachments");
  for (const { name, expiresAt } of files) {
    await expectExpiry(selected, name, expiresAt);
  }
  await page.getByRole("button", { name: "发送" }).click();
  await expect(selected.locator(".qa-attachment-card")).toHaveCount(0);
  for (const { name, expiresAt } of files) {
    await expectExpiry(page, name, expiresAt);
  }

  // Simulate reopening a session after the storage metadata no longer supplies a date.
  for (const attachment of qa.state.attachments.values()) attachment.expiresAt = null;
  const sessionId = [...qa.state.uploads.values()][0].sessionId;
  await page.goto(`/qa/${sessionId}`);
  for (const { name } of files) {
    await expectExpiry(page, name, null);
  }
});

test("image attachment expires locally and hides its thumbnail and open action", async ({
  page,
}) => {
  const start = new Date("2026-12-22T08:00:00Z");
  await page.clock.install({ time: start });
  await page.clock.pauseAt(new Date(start.getTime() + 1000));
  const soon = new Date(start.getTime() + 2000).toISOString();
  const snapshot = completedSnapshot({
    sessionId: QA_IDS.yesterdaySession,
    origin: { type: "DIRECT" },
    messages: [
      userMessage({
        text: "图里的气温有什么变化？",
        attachments: [
          {
            attachmentId: QA_IDS.attachment,
            filename: "观测记录.png",
            mediaType: "image/png",
            sizeBytes: 2275,
            expiresAt: soon,
            availability: "AVAILABLE",
          },
        ],
      }),
      assistantMessage({ content: "午后气温最高，傍晚开始回落。" }),
    ],
    sourceSummaries: [],
  });
  await setupProductionQa(page, snapshot, "日间气温变化");
  await page.route("**/attachments/*/open", (route) =>
    route.fulfill({ contentType: "image/png", path: observationChartPath }),
  );
  await page.goto(`/qa/${QA_IDS.yesterdaySession}`);
  const card = page.getByRole("article", { name: "附件 观测记录.png" });
  await expect(card.getByRole("link", { name: "打开附件 观测记录.png" })).toBeVisible();
  await expect
    .poll(() => card.locator("img").evaluate((node) => node.naturalWidth))
    .toBeGreaterThan(0);
  await page.clock.fastForward(1000);
  await expect(card).toHaveAttribute("data-attachment-available", "false");
  await expect(card).toContainText("文件已过期");
  await expect(card.locator("img, a")).toHaveCount(0);
  if (process.env.QA_EVIDENCE_DIR)
    await page.screenshot({ path: process.env.QA_EVIDENCE_DIR + "/preview-expired.png" });
});

test("four QA entries freeze origin payloads and anonymous entry preserves the login target", async ({
  page,
}) => {
  const account = createAccountDouble();
  const discovery = createDiscoveryDouble({ empty: true });
  const qa = createQaDouble();
  await account.attach(page);
  await discovery.attach(page);
  await qa.attach(page);
  const sectionId = "bbbbbbbb-bbbb-4bbb-8bbb-000000000001";
  const materialVersionId = "cccccccc-cccc-4ccc-8ccc-000000000001";
  const target = `/qa?courseId=${QA_IDS.course}&sectionId=${sectionId}`;
  await page.goto(target);
  await expect(page).toHaveURL(/\/login\?redirect=/);
  expect(new URL(page.url()).searchParams.get("redirect")).toBe(target);
  expect(qa.state.requests.some((item) => item.pathname.startsWith("/api/v1/qa/"))).toBe(false);

  account.signInAs("student@example.test");
  const cases = [
    { path: "/qa", expected: { origin: "DIRECT" } },
    {
      path: `/qa?courseId=${QA_IDS.course}`,
      expected: { origin: "COURSE", courseId: QA_IDS.course },
    },
    {
      path: `/qa?courseId=${QA_IDS.course}&sectionId=${sectionId}`,
      expected: { origin: "SECTION", courseId: QA_IDS.course, sectionId },
    },
    {
      path: `/qa?courseId=${QA_IDS.course}&materialVersionId=${materialVersionId}`,
      expected: { origin: "MATERIAL", courseId: QA_IDS.course, materialVersionId },
    },
  ];
  for (const [index, item] of cases.entries()) {
    await page.goto(item.path);
    await page.getByRole("textbox", { name: "输入问题" }).fill(`入口 ${index + 1}`);
    await page.getByRole("button", { name: "发送" }).click();
    await expect
      .poll(
        () =>
          qa.state.requests.filter(
            (request) => request.method === "POST" && request.pathname === "/api/v1/qa/sessions",
          ).length,
      )
      .toBe(index + 1);
    const creates = qa.state.requests.filter(
      (request) => request.method === "POST" && request.pathname === "/api/v1/qa/sessions",
    );
    expect(creates[index].body).toMatchObject(item.expected);
  }
  await page.reload();
  await expect(page.getByRole("form", { name: "提问输入区" })).toBeVisible();
});

test("shared renderer blocks active HTML and unsafe links while extensions fall back safely", async ({
  page,
}) => {
  const safe = completedSnapshot({
    sessionId: QA_IDS.earlierSession,
    origin: { type: "DIRECT" },
    messages: [
      userMessage({ text: "<img src=x onerror=window.__qaXss=2>" }),
      assistantMessage({
        content: [
          "<script>window.__qaXss=1</script>",
          "[坏链接](javascript:alert(1)) [安全链接](https://example.test/doc)",
          "```mermaid\n%%{init: {'securityLevel':'loose'}}%%\ngraph TD; A-->B\n```",
          "$E=mc^2$",
          "$$\n\\frac{1}{2}\n$$",
          "```text\n[cite:1]\n```",
          '::material{ref="m1"}',
        ].join("\n\n"),
      }),
    ],
    sourceSummaries: [],
  });
  const unclosed = completedSnapshot({
    sessionId: QA_IDS.yesterdaySession,
    origin: { type: "DIRECT" },
    messages: [userMessage(), assistantMessage({ content: "```text\n[cite:1]\n未闭合" })],
    sourceSummaries: [citation(QA_IDS.citation, QA_IDS.answer, { ordinal: 1 })],
  });
  const { qa } = await setupProductionQa(page, safe);
  qa.seedSession(unclosed, { title: "未闭合围栏" });
  await page.goto(`/qa/${QA_IDS.earlierSession}`);
  const markdown = page.locator(".qa-message-assistant .qa-markdown").first();
  await expect(markdown).toContainText("<script>window.__qaXss=1</script>");
  expect(await page.evaluate(() => window.__qaXss)).toBeUndefined();
  await expect(markdown.locator("img, script")).toHaveCount(0);
  await expect(markdown.locator('a[href^="javascript:"]')).toHaveCount(0);
  const safeLink = markdown.getByRole("link", { name: "安全链接" });
  await expect(safeLink).toHaveAttribute("href", "https://example.test/doc");
  await expect(safeLink).toHaveAttribute("rel", /noopener/u);
  await expect(markdown.locator(".qa-mermaid")).toContainText("graph TD; A-->B");
  await expect(markdown.getByRole("math")).toHaveCount(2);
  await expect(markdown).toContainText('::material{ref="m1"}');
  await expect(markdown.getByRole("button", { name: /查看引用/ })).toHaveCount(0);
  await expect(page.getByText("<img src=x onerror=window.__qaXss=2>")).toBeVisible();

  await page.goto(`/qa/${QA_IDS.yesterdaySession}`);
  await expect(page.locator(".qa-code-fallback")).toContainText("```text");
  await expect(page.locator(".qa-code-fallback")).toContainText("未闭合");
  await expect(page.getByRole("button", { name: /查看引用/ })).toHaveCount(0);
});

for (const width of [1280, 390]) {
  test(`image thumbnail opens through the private attachment endpoint at ${width}px`, async ({
    page,
  }) => {
    await page.setViewportSize({ width, height: 844 });
    const image = {
      attachmentId: QA_IDS.attachment,
      filename: "观测记录.png",
      mediaType: "image/png",
      sizeBytes: 2275,
      expiresAt: null,
      availability: "AVAILABLE",
    };
    const snapshot = completedSnapshot({
      sessionId: QA_IDS.yesterdaySession,
      origin: { type: "DIRECT" },
      messages: [
        userMessage({ text: "图里的气温有什么变化？", attachments: [image] }),
        assistantMessage({ content: "午后气温最高，傍晚开始回落。" }),
      ],
      sourceSummaries: [],
    });
    const { qa } = await setupProductionQa(page, snapshot);
    const path = `/api/v1/qa/sessions/${snapshot.sessionId}/attachments/${image.attachmentId}/open`;
    await page.route("**" + path, (route) =>
      route.fulfill({
        contentType: "image/png",
        path: observationChartPath,
      }),
    );
    await page.goto("/qa/" + snapshot.sessionId);
    const card = page.locator(".qa-attachment-card");
    const thumb = card.locator("img");
    await expect(thumb).toBeVisible();
    await expect.poll(() => thumb.evaluate((node) => node.naturalWidth)).toBeGreaterThan(0);
    await expect(thumb).toHaveAttribute("src", path);
    await expect(card).not.toContainText("有效期至");
    await expect(card.getByRole("link")).toHaveAttribute("href", path);
    expect(await card.evaluate((node) => node.scrollWidth <= node.clientWidth)).toBe(true);
    qa.state.sessions.get(snapshot.sessionId).title = "日间气温变化";
    await expect(page.locator(".qa-topbar h1")).toHaveText("日间气温变化", { timeout: 8000 });
    await expect(page.locator(".qa-history-item.is-active")).toContainText("日间气温变化");
    if (process.env.QA_EVIDENCE_DIR)
      await page.screenshot({ path: process.env.QA_EVIDENCE_DIR + `/preview-${width}.png` });
  });
}

for (const [failure, rejectPreview] of [
  ["offline", (route) => route.abort("internetdisconnected")],
  ["503", (route) => route.fulfill({ status: 503, json: { code: "STORAGE_UNAVAILABLE" } })],
  ["expired signature", (route) => route.fulfill({ status: 403, body: "Request has expired" })],
]) {
  test(`failed image preview falls back to a file icon and can be opened again (${failure})`, async ({
    page,
    context,
  }) => {
    const image = {
      attachmentId: QA_IDS.attachment,
      filename: "观测记录.png",
      mediaType: "image/png",
      sizeBytes: 2275,
      expiresAt: null,
      availability: "AVAILABLE",
    };
    const pdf = {
      ...image,
      attachmentId: "bbbbbbbb-bbbb-4bbb-8bbb-000000000003",
      filename: "课堂笔记.pdf",
      mediaType: "application/pdf",
    };
    const snapshot = completedSnapshot({
      sessionId: QA_IDS.yesterdaySession,
      origin: { type: "DIRECT" },
      messages: [
        userMessage({ text: "图里的气温有什么变化？", attachments: [image, pdf] }),
        assistantMessage({ content: "午后气温最高，傍晚开始回落。" }),
      ],
      sourceSummaries: [],
    });
    await setupProductionQa(page, snapshot, "日间气温变化");
    const path = `/api/v1/qa/sessions/${snapshot.sessionId}/attachments/${image.attachmentId}/open`;
    let recovered = false;
    await context.route(`**${path}`, (route) =>
      recovered
        ? route.fulfill({ contentType: "image/png", path: observationChartPath })
        : rejectPreview(route),
    );

    await page.goto(`/qa/${snapshot.sessionId}`);
    const card = page.getByRole("article", { name: "附件 观测记录.png" });
    const open = card.getByRole("link", { name: "打开附件 观测记录.png" });
    await expect(card.locator('.qa-attachment-card-icon[data-kind="image"] svg')).toBeVisible();
    await expect(card.locator(".qa-attachment-card-meta")).toContainText("图片");
    await expect(card.locator("img")).toHaveCount(0);
    await expect(card).toHaveAttribute("data-attachment-available", "true");
    await expect(card).not.toContainText("文件已过期");
    await expect(open).toBeVisible();
    await expect(open).toHaveAttribute("href", path);
    await expect(page.getByRole("link", { name: "打开附件 课堂笔记.pdf" })).toBeVisible();
    const evidenceDir = failure === "503" && process.env.QA_EVIDENCE_DIR;
    if (evidenceDir) await page.screenshot({ path: evidenceDir + "/preview-fallback.png" });

    recovered = true;
    const [popup, response] = await Promise.all([
      page.waitForEvent("popup"),
      context.waitForEvent("response", {
        predicate: (item) =>
          item.request().isNavigationRequest() && new URL(item.url()).pathname === path,
      }),
      open.click(),
    ]);
    expect(response.status()).toBe(200);
    await expect
      .poll(() => popup.locator("img").evaluate((node) => node.naturalWidth))
      .toBeGreaterThan(0);
    if (evidenceDir) await popup.screenshot({ path: evidenceDir + "/preview-reopened.png" });
    await popup.close();
  });
}

test("回答句尾连续编号按当前版本显示两条可点击引用", async ({ page }) => {
  const snapshot = completedSnapshot({
    messages: [
      userMessage(),
      assistantMessage({
        content: "14时广场与林下温差为 4.8℃（广场36.4℃ − 林下31.6℃）。[cite:1,2]",
      }),
    ],
    sourceSummaries: [
      citation(QA_IDS.citation, QA_IDS.answer, { ordinal: 1 }),
      citation(QA_IDS.citation2, QA_IDS.answer, { ordinal: 2 }),
    ],
  });
  await setupProductionQa(page, snapshot);
  await page.goto(`/qa/${QA_IDS.session}`);
  const body = page.locator(".qa-answer-body");
  await expect(body).toContainText("4.8℃");
  await expect(body).toHaveAttribute("data-answer-scope", "material");
  await expect(body).not.toContainText("[cite:");
  await expect(body.getByRole("button", { name: "查看引用 1" })).toBeVisible();
  await body.getByRole("button", { name: "查看引用 2" }).click();
  await expect(page.locator("aside.qa-citation-panel")).toBeVisible();
});

test("普通正文句号前的引用保留句号并打开当前回答的依据", async ({ page }) => {
  const snapshot = completedSnapshot({
    origin: { type: "DIRECT" },
    messages: [
      userMessage({ text: "如何比较校园广场与林下的气温？" }),
      assistantMessage({ content: "在同一时刻、同一高度测量两处气温，再计算温差 [cite:1]。" }),
    ],
    sourceSummaries: [
      citation(QA_IDS.citation, QA_IDS.answer, {
        titleSnapshot: "校园测温指南",
        courseTitleSnapshot: "城市热岛调查",
        fileNameSnapshot: "guide.pdf",
        locators: [{ unitRef: "p=1", start: null, end: null }],
      }),
    ],
  });
  await setupProductionQa(page, snapshot, "校园温差测量");
  await page.goto("/qa/" + QA_IDS.session);
  const body = page.locator(".qa-answer-body");
  await expect(body).toHaveAttribute("data-answer-scope", "material");
  await expect(body).toContainText("再计算温差。");
  await expect(body).not.toContainText("[cite:");
  await body.getByRole("button", { name: "查看引用 1" }).click();
  const panel = page.locator("aside.qa-citation-panel");
  await expect(panel.getByRole("heading", { name: "校园测温指南" })).toBeVisible();
  await expect(panel.getByText("第 1 页", { exact: true })).toBeVisible();
});

test("引用块、代码、公式和转义示例不得触发回答引用", async ({ page }) => {
  const content =
    "> 示例。[cite:1]\n\n~~~\n代码。[cite:1]\n~~~\n\n$$\nx=1。[cite:1]\n$$\n\n转义。\\[cite:1]\n\n未绑定。[cite:9]";
  const snapshot = completedSnapshot({
    messages: [userMessage(), assistantMessage({ content })],
    sourceSummaries: [citation(QA_IDS.citation, QA_IDS.answer, { ordinal: 1 })],
  });
  await setupProductionQa(page, snapshot);
  await page.goto("/qa/" + QA_IDS.session);
  const body = page.locator(".qa-answer-body");
  await expect(body).toHaveAttribute("data-answer-scope", "uncited");
  await expect(body.getByRole("button", { name: "查看引用 1" })).toHaveCount(0);
  await expect(body.locator("blockquote")).toContainText("示例。[cite:1]");
  await expect(body).toContainText("未绑定。[cite:9]");
});

test("引用块和列表续行保留标记，空行后的正文才显示角标", async ({ page }) => {
  const content =
    "> 城市测温示例\n引文续行 [cite:1]。\n\n- 测点记录示例\n  列表续行 [cite:1]。\n\n两处测点应使用同一高度 [cite:1]。";
  const snapshot = completedSnapshot({
    origin: { type: "DIRECT" },
    messages: [userMessage({ text: "如何核对测点记录中的示例？" }), assistantMessage({ content })],
    sourceSummaries: [
      citation(QA_IDS.citation, QA_IDS.answer, {
        titleSnapshot: "校园测温指南",
        courseTitleSnapshot: "城市热岛调查",
        fileNameSnapshot: "guide.pdf",
      }),
    ],
  });
  await setupProductionQa(page, snapshot, "核对测点记录");
  await page.goto("/qa/" + QA_IDS.session);
  const body = page.locator(".qa-answer-body");
  await expect(body).toContainText("引文续行 [cite:1]。");
  await expect(body).toContainText("列表续行 [cite:1]。");
  await expect(body).toContainText("两处测点应使用同一高度。");
  await expect(body.getByRole("button", { name: "查看引用 1" })).toHaveCount(1);
});

test("引用按所在行校验，前置标记和含零的编号组保持原文", async ({ page }) => {
  const content = "[cite:1]\n正文。\n[cite:0,1]\n说明。[cite:1]";
  const snapshot = completedSnapshot({
    messages: [userMessage(), assistantMessage({ content })],
    sourceSummaries: [citation(QA_IDS.citation, QA_IDS.answer, { ordinal: 1 })],
  });
  await setupProductionQa(page, snapshot);
  await page.goto("/qa/" + QA_IDS.session);
  const body = page.locator(".qa-answer-body");
  await expect(body.getByRole("button", { name: "查看引用 1" })).toHaveCount(1);
  await expect(body).toContainText("[cite:1]");
  await expect(body).toContainText("[cite:0,1]");
});
