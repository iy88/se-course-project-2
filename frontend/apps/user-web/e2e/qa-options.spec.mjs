import { expect, test } from "@playwright/test";
import { QA_IDS, completedSnapshot, contextUsage } from "./support/fake-qa-api.mjs";
import { contextLimitAlert, setupQaPage as setup, sseFrame } from "./support/setup-qa-page.mjs";

test("新会话可预设思考和查询改写，点击附件不丢失首问选项", async ({ page }) => {
  const { qa } = await setup(page);
  await page.goto("/qa");
  await page.getByRole("button", { name: "生成选项，思考强度中" }).press("Enter");
  const slider = page.getByRole("slider", { name: "思考强度" });
  await expect(slider).toHaveAttribute("aria-valuetext", "中");
  const rewrite = page.getByRole("switch", { name: "查询改写" });
  await page.keyboard.press("Tab");
  await expect(rewrite).toBeFocused();
  await expect(page.getByRole("tooltip")).toContainText("额外消耗额度");
  await rewrite.press("Space");
  await expect(rewrite).toBeChecked();
  const reset = page.getByRole("button", { name: "恢复默认设置" });
  await page.keyboard.press("Tab");
  await expect(reset).toBeFocused();
  await expect(page.getByRole("tooltip")).toHaveText("恢复默认设置");
  await page.keyboard.press("Tab");
  await expect(slider).toBeFocused();
  await slider.press("Home");
  await expect(slider).toHaveAttribute("aria-valuetext", "关闭");
  await slider.press("ArrowRight");
  await expect(slider).toHaveAttribute("aria-valuetext", "低");
  await slider.press("End");
  await expect(slider).toHaveAttribute("aria-valuetext", "高");
  await reset.click();
  await expect(slider).toHaveAttribute("aria-valuetext", "中");
  await expect(rewrite).not.toBeChecked();
  await expect(reset).toBeDisabled();
  await slider.press("End");
  await rewrite.click();
  const chooser = page.waitForEvent("filechooser");
  await page.getByRole("button", { name: "添加附件" }).click();
  await (await chooser).setFiles([]);
  expect(qa.state.requests.some((item) => item.method === "POST")).toBe(false);
  await page.getByRole("textbox", { name: "输入问题" }).fill("如何理解低通滤波？");
  await page.getByRole("button", { name: "发送", exact: true }).click();
  await expect
    .poll(() => qa.state.requests.find((item) => item.body?.operation === "ASK")?.body.options)
    .toEqual({ queryRewriteEnabled: true, thinkingLevel: "HIGH" });
});

test("鼠标拖动时滑块连续移动，松手后吸附四个等距档位", async ({ page }) => {
  const { qa } = await setup(page);
  await page.goto("/qa");
  const trigger = page.getByRole("button", { name: /生成选项/ });
  await expect(trigger).toHaveText("思考 · 中");
  await trigger.click();
  const panel = page.getByRole("group", { name: "生成选项" });
  const labels = panel.locator(".qa-scale-labels button");
  await expect(labels).toHaveText(["关闭", "低", "中", "高"]);
  const ticks = await labels.evaluateAll((elements) =>
    elements.map((element) => {
      const bounds = element.getBoundingClientRect();
      return bounds.left + bounds.width / 2;
    }),
  );
  const interval = ticks[1] - ticks[0];
  expect(ticks[2] - ticks[1]).toBeCloseTo(interval, 0);
  expect(ticks[3] - ticks[2]).toBeCloseTo(interval, 0);
  const thumb = panel.locator(".qa-thinking-thumb");
  const centerX = async () => {
    const bounds = await thumb.boundingBox();
    return bounds.x + bounds.width / 2;
  };
  const slider = page.getByRole("slider", { name: "思考强度" });
  const bounds = await slider.boundingBox();
  const y = bounds.y + bounds.height / 2;
  const between = ticks[1] + interval * 0.38;
  await page.mouse.move(ticks[2], y);
  await page.mouse.down();
  await page.mouse.move(between, y, { steps: 6 });
  await expect.poll(centerX).toBeCloseTo(between, 0);
  await expect(slider).toHaveAttribute("aria-valuetext", "低");
  await expect(trigger).toContainText("思考 · 中");
  await page.mouse.up();
  await expect.poll(centerX).toBeCloseTo(ticks[1], 0);
  await expect(panel.locator("strong")).toHaveText("思考强度 · 低");
  await expect(trigger).toContainText("思考 · 低");
  expect(qa.state.requests.some((item) => item.method === "POST")).toBe(false);
});

test("上下文圆环按当前是否关闭思考切换服务端输入上限", async ({ page }) => {
  const { qa } = await setup(page);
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
  const trigger = page.getByRole("button", { name: /生成选项/ });
  const ring = page.getByRole("button", { name: /上下文用量/ });
  await expect(trigger).toHaveText("思考 · 中");
  await expect(ring).toHaveAccessibleName("上下文用量 15%，已用 18k / 120k tokens");
  await trigger.click();
  await page.getByRole("button", { name: "关闭", exact: true }).click();
  await expect(ring).toHaveAccessibleName("上下文用量 8%，已用 18k / 240k tokens");
  await ring.click();
  await expect(page.getByRole("tooltip")).toContainText("18k / 240k tokens");
  await trigger.click();
  await page.getByRole("button", { name: "高", exact: true }).click();
  await expect(ring).toHaveAccessibleName("上下文用量 15%，已用 18k / 120k tokens");
  expect(qa.state.requests.some((item) => item.method === "POST")).toBe(false);
});

test.describe("触屏思考档位", () => {
  test.use({ hasTouch: true, isMobile: true, viewport: { width: 390, height: 844 } });

  test("触摸拖动和点击标签都可选择档位", async ({ page }) => {
    const { qa } = await setup(page);
    await page.goto("/qa");
    const trigger = page.getByRole("button", { name: /生成选项/ });
    await expect(trigger).toHaveText("思考 · 中");
    await trigger.tap();
    const panel = page.getByRole("group", { name: "生成选项" });
    const slider = panel.getByRole("slider", { name: "思考强度" });
    await expect(slider).toBeInViewport();
    const bounds = await panel.boundingBox();
    expect(bounds.x).toBeGreaterThan(0);
    expect(bounds.x + bounds.width).toBeLessThan(390);
    const thumb = await panel.locator(".qa-thinking-thumb").boundingBox();
    const high = await panel.getByRole("button", { name: "高", exact: true }).boundingBox();
    const cdp = await page.context().newCDPSession(page);
    const y = Math.round(thumb.y + thumb.height / 2);
    const startX = Math.round(thumb.x + thumb.width / 2);
    const endX = Math.round(high.x + high.width / 2 - 9);
    await cdp.send("Input.dispatchTouchEvent", {
      type: "touchStart",
      touchPoints: [{ x: startX, y }],
    });
    await cdp.send("Input.dispatchTouchEvent", {
      type: "touchMove",
      touchPoints: [{ x: endX, y }],
    });
    await cdp.send("Input.dispatchTouchEvent", { type: "touchEnd", touchPoints: [] });
    await cdp.detach();
    await expect(slider).toHaveAttribute("aria-valuetext", "高");
    await panel.getByRole("button", { name: "关闭", exact: true }).tap();
    await expect(trigger).toContainText("关闭思考");
    expect(qa.state.requests.some((item) => item.method === "POST")).toBe(false);
  });
});

test("未验证模型能力时不展示档位，提交由服务端校验", async ({ page }) => {
  const { qa } = await setup(page);
  await page.route("**/qa/capabilities", (route) =>
    route.fulfill({
      json: {
        generationOptionsCapabilities: {
          queryRewriteEnabledSupported: true,
          queryRewriteEnabledDefault: false,
          supportedThinkingLevels: [],
          defaultThinkingLevel: "MEDIUM",
          optionsVersion: "qa-generation-options-v2",
        },
        configVersion: "a".repeat(64),
        attachmentLimits: { maxCount: 20, maxBytes: 104857600 },
      },
    }),
  );
  await page.goto("/qa");
  const trigger = page.getByRole("button", { name: "生成选项" });
  await trigger.click();
  const panel = page.getByRole("group", { name: "生成选项" });
  await expect(panel).toContainText("当前模型不支持调整思考强度");
  await expect(panel.getByRole("slider")).toHaveCount(0);
  await expect(panel.getByRole("switch", { name: "查询改写" })).not.toBeChecked();
  expect(qa.state.requests.some((item) => item.method === "POST")).toBe(false);
  qa.failNextGeneration({
    status: 422,
    code: "QA_MODEL_OPTION_UNSUPPORTED",
    message: "当前模型不支持该思考强度。",
  });
  const editor = page.getByRole("textbox", { name: "输入问题" });
  await editor.fill("解释低通滤波");
  await page.getByRole("button", { name: "发送", exact: true }).click();
  await expect(page.getByRole("alert")).toContainText("当前模型不支持该思考强度");
  await expect(editor).toHaveValue("解释低通滤波");
  expect(qa.state.requests.find((item) => item.body?.operation === "ASK")?.body.options).toEqual({
    queryRewriteEnabled: false,
  });
});

test("编辑和重新生成使用当前选项，历史回答可切回", async ({ page }) => {
  const { qa } = await setup(page);
  const historical = completedSnapshot();
  historical.messages[1].generationOptions = {
    requested: { queryRewriteEnabled: false, thinkingLevel: null },
    effective: { queryRewriteEnabled: false, thinkingLevel: "MEDIUM" },
    version: "qa-generation-options-v2",
  };
  qa.seedSession(historical);
  await page.goto(`/qa/${QA_IDS.session}`);
  const answer = page.getByText("低通滤波保留低频成分，抑制高频噪声。");
  await expect(answer).toBeVisible();
  await page.getByRole("button", { name: "编辑", exact: true }).click();
  await page.getByRole("textbox", { name: "输入问题" }).fill("解释低通滤波（修改版）");
  const options = page.getByRole("button", { name: /生成选项/ });
  await options.click();
  await page.getByRole("button", { name: "关闭", exact: true }).click();
  const ring = page.getByRole("button", { name: /上下文用量/ });
  await expect(ring).toHaveAccessibleName("上下文用量 15%，已用 18k / 120k tokens");
  await page.getByRole("switch", { name: "查询改写" }).click();
  expect(qa.state.requests.some((item) => item.method === "POST")).toBe(false);
  await expect(answer).toBeVisible();
  await page.getByRole("button", { name: "发送修改" }).click();
  await expect(page.getByText("修改后的回答：低通滤波用于保留低频信号。")).toBeVisible();
  expect(qa.state.requests.find((item) => item.body?.operation === "EDIT")?.body.options).toEqual({
    queryRewriteEnabled: true,
    thinkingLevel: "OFF",
  });

  qa.answerSwitch(QA_IDS.session, { [QA_IDS.answer]: historical });
  await page.getByRole("button", { name: "上一版本" }).first().click();
  await expect(answer).toBeVisible();
  await options.click();
  await page.getByRole("button", { name: "低", exact: true }).click();
  await page.getByRole("switch", { name: "查询改写" }).click();
  await page.getByRole("button", { name: "重新生成" }).click();
  await expect
    .poll(
      () => qa.state.requests.find((item) => item.body?.operation === "REGENERATE")?.body.options,
    )
    .toEqual({ queryRewriteEnabled: false, thinkingLevel: "LOW" });
});

test("生成选项浮在按钮上方，不撑高输入框，只提交支持的档位", async ({ page }) => {
  const { qa } = await setup(page);
  qa.seedSession(
    completedSnapshot({
      generationOptionsCapabilities: {
        queryRewriteEnabledSupported: true,
        queryRewriteEnabledDefault: false,
        supportedThinkingLevels: ["LOW", "HIGH"],
        defaultThinkingLevel: "LOW",
        optionsVersion: "qa-generation-options-v2",
      },
    }),
  );
  await page.goto(`/qa/${QA_IDS.session}`);
  const editor = page.getByRole("textbox", { name: "输入问题" });
  await editor.fill("请再举个例子");
  const trigger = page.getByRole("button", { name: /生成选项/ });
  const form = page.getByRole("form", { name: "提问输入区" });
  const panel = page.getByRole("group", { name: "生成选项" });
  const slider = page.getByRole("slider", { name: "思考强度" });
  const box = await form.boundingBox();
  await trigger.click();
  await expect(panel).toBeVisible();
  const expanded = await form.boundingBox();
  expect(expanded.height).toBeCloseTo(box.height, 0);
  const popover = await panel.boundingBox();
  expect(popover.width).toBeLessThan(300);
  const context = await form.locator(".qa-context-ring").boundingBox();
  const preview = await form.locator(".qa-preview-toggle").boundingBox();
  const toggle = await trigger.boundingBox();
  expect(popover.y + popover.height).toBeLessThan(toggle.y);
  expect(popover.x + popover.width).toBeCloseTo(toggle.x + toggle.width, 0);
  expect(context.x).toBeLessThan(toggle.x);
  expect(preview.x).toBeGreaterThan(toggle.x);
  await expect(panel.getByRole("button", { name: "中", exact: true })).toHaveCount(0);
  await slider.press("End");
  await expect(slider).toHaveAttribute("aria-valuetext", "高");
  await page.getByRole("button", { name: "恢复默认设置" }).click();
  await expect(slider).toHaveAttribute("aria-valuetext", "低");
  await panel.getByRole("button", { name: "低", exact: true }).click();
  await page.getByRole("switch", { name: "查询改写" }).click();
  await page.setViewportSize({ width: 320, height: 600 });
  const bounds = await panel.boundingBox();
  expect(bounds.x).toBeGreaterThan(0);
  expect(bounds.x + bounds.width).toBeLessThan(320);
  expect(bounds.y + bounds.height).toBeLessThan((await trigger.boundingBox()).y);
  await page.getByRole("switch", { name: "查询改写" }).hover();
  const tip = await panel.getByRole("tooltip").boundingBox();
  expect(tip.x).toBeGreaterThanOrEqual(0);
  expect(tip.x + tip.width).toBeLessThanOrEqual(320);
  await page.keyboard.press("Escape");
  await expect(panel).toBeHidden();
  await expect(trigger).toBeFocused();
  await expect(trigger).toContainText("低");
  await page.getByRole("button", { name: "发送", exact: true }).click();
  await expect
    .poll(() => qa.state.requests.find((item) => item.body?.operation === "ASK")?.body.options)
    .toEqual({ queryRewriteEnabled: true, thinkingLevel: "LOW" });
});

test("重新生成超限可编辑对应问题，取消后恢复已有草稿", async ({ page }) => {
  const { qa } = await setup(page);
  await page.goto(`/qa/${QA_IDS.session}`);
  const input = page.getByRole("textbox", { name: "输入问题" });
  await input.fill("下一条草稿");
  qa.failNextGeneration({ status: 422, code: "QA_CONTEXT_LIMIT_EXCEEDED", message: "输入过长" });
  await page.getByRole("button", { name: "重新生成" }).click();
  await contextLimitAlert(page).getByRole("button", { name: "编辑问题" }).click();
  await expect(input).toHaveValue("解释低通滤波");
  await expect(input).toBeFocused();
  await expect(contextLimitAlert(page)).toHaveCount(0);
  await page.getByRole("button", { name: "取消编辑" }).click();
  await expect(input).toHaveValue("下一条草稿");
});

test("移动端流式超限覆盖通用失败文案，可新建对话或编辑原问题", async ({ page }) => {
  await page.setViewportSize({ width: 360, height: 740 });
  const { qa } = await setup(page);
  const [question, answer] = completedSnapshot().messages;
  const running = completedSnapshot({
    activeGeneration: { answerVersionId: QA_IDS.answer, state: "RUNNING" },
    messages: [
      question,
      { ...answer, status: "RUNNING", endedAt: undefined, content: "", thinking: null },
    ],
    sourceSummaries: [],
  });
  qa.seedSession(running);
  qa.scriptStream(QA_IDS.session, () =>
    sseFrame("3", "failed", {
      answerVersionId: QA_IDS.answer,
      state: "FAILED",
      historyRevision: "3",
      finalCitations: [],
      code: "QA_CONTEXT_LIMIT_EXCEEDED",
      message: "生成失败",
      retryable: false,
    }),
  );
  await page.goto(`/qa/${QA_IDS.session}`);
  const alert = contextLimitAlert(page);
  await expect(alert).toBeVisible();
  await expect(alert.getByRole("button", { name: "重试" })).toHaveCount(0);
  const link = alert.getByRole("link", { name: "新建对话" });
  await expect(link).toBeInViewport({ ratio: 1 });
  const popup = page.waitForEvent("popup");
  await link.click();
  const other = await popup;
  await expect(other).toHaveURL("/qa");
  await other.close();
  await alert.getByRole("button", { name: "编辑问题" }).click();
  const input = page.getByRole("textbox", { name: "输入问题" });
  await expect(input).toHaveValue("解释低通滤波");
  await expect(input).toBeFocused();
  expect(qa.state.requests.some((item) => item.method === "POST")).toBe(false);
  await input.fill("低通？");
  await page.getByRole("button", { name: "发送修改" }).click();
  await expect
    .poll(() => qa.state.requests.find((r) => r.body?.operation === "EDIT")?.body.targetMessageId)
    .toBe(QA_IDS.question);
});
