import { expect, test } from "@playwright/test";
import { setupQaPage as setup } from "./support/setup-qa-page.mjs";

test("附件在输入区顶部单行滚动，发送后按等宽网格换行，上传地址独立", async ({ page }) => {
  const { qa } = await setup(page);
  await page.goto("/qa");
  const files = Array.from({ length: 5 }, (_, index) => ({
    name: index === 4 ? "很长的课件标题".repeat(8) + ".pdf" : `第${index + 1}章.pdf`,
    mimeType: "application/pdf",
    buffer: Buffer.from(`slides ${index}`),
  }));
  const grid = page.locator(".qa-selected-attachments");
  const cards = grid.getByRole("article");
  await page.locator("input[type=file]").setInputFiles(files);
  await expect(cards).toHaveCount(files.length);
  const first = cards.first();
  const remove = first.getByRole("button", { name: /移除附件/ });
  await page.mouse.move(1, 1);
  await expect(remove).toHaveCSS("opacity", "0");
  const before = await first.boundingBox();
  await first.hover();
  await expect(remove).toHaveCSS("opacity", "1");
  await expect(cards.nth(1).locator(".qa-attachment-remove")).toHaveCSS("opacity", "0");
  expect(await first.boundingBox()).toEqual(before);
  await page.mouse.move(1, 1);
  await expect(remove).toHaveCSS("opacity", "0");
  await first.getByRole("link").focus();
  await page.keyboard.press("Tab");
  await expect(remove).toBeFocused();
  await expect(remove).toHaveCSS("opacity", "1");
  const uploadIds = qa.state.putRequests.map((put) => put.uploadId);
  expect(new Set(uploadIds).size).toBe(files.length);
  expect(qa.state.confirmRequests).toEqual(uploadIds);
  for (const id of uploadIds) {
    const upload = qa.state.uploads.get(id);
    const file = files.find((item) => item.name === upload.filename);
    expect(upload.content).toEqual(file.buffer);
  }
  const editor = page.getByRole("textbox", { name: "输入问题" });
  await expect(grid).toHaveCSS("scrollbar-width", "none");
  for (const width of [1280, 860, 390]) {
    await page.setViewportSize({ width, height: 820 });
    const strip = await grid.boundingBox();
    expect(strip.y + strip.height).toBeLessThan((await editor.boundingBox()).y);
    const rows = await cards.evaluateAll((nodes) => nodes.map((node) => node.offsetTop));
    expect(new Set(rows).size).toBe(1);
  }
  await expect(grid).not.toHaveAttribute("data-left");
  await expect(grid).toHaveAttribute("data-right");
  await grid.hover();
  await page.mouse.wheel(0, 160);
  await expect(grid).toHaveAttribute("data-left");
  await expect(grid).toHaveAttribute("data-right");
  await page.mouse.wheel(1200, 0);
  await expect(grid).not.toHaveAttribute("data-right");
  await expect(grid).toHaveAttribute("data-left");
  await expect(cards.last()).toBeInViewport({ ratio: 0.99 });

  await editor.fill("比较这些课件");
  await page.getByRole("button", { name: "发送", exact: true }).click();
  const sent = page.locator(".qa-message-attachments");
  await expect(sent.getByRole("article")).toHaveCount(files.length);
  for (const [width, columns] of [
    [1280, 2],
    [390, 1],
  ]) {
    await page.setViewportSize({ width, height: 820 });
    const boxes = await sent.getByRole("article").evaluateAll((nodes) =>
      nodes.map((node) => {
        const { x, y, width } = node.getBoundingClientRect();
        return { x, y, width, overflow: node.scrollWidth > node.clientWidth };
      }),
    );
    expect(boxes.filter((box) => box.y === boxes[0].y)).toHaveLength(columns);
    for (const [index, box] of boxes.entries()) {
      expect(box.overflow).toBe(false);
      expect(box.x).toBeCloseTo(boxes[index % columns].x, 0);
      expect(box.width).toBeCloseTo(boxes[0].width, 0);
    }
  }
});

test("附件类型使用不同图标和颜色，同时保留可读的类型名称", async ({ page }) => {
  await setup(page);
  await page.goto("/qa");
  const office = "application/vnd.openxmlformats-officedocument";
  const formats = [
    ["pdf", "application/pdf", "PDF"],
    ["docx", office + ".wordprocessingml.document", "Word"],
    ["xlsx", office + ".spreadsheetml.sheet", "Excel"],
    ["pptx", office + ".presentationml.presentation", "PowerPoint"],
    ["csv", "text/csv", "CSV"],
    ["md", "text/markdown", "Markdown"],
    ["txt", "text/plain", "文本"],
  ];
  await page.locator("input[type=file]").setInputFiles(
    formats.map(([ext, mimeType]) => ({
      name: "资料." + ext,
      mimeType,
      buffer: Buffer.from(ext),
    })),
  );
  const grid = page.locator(".qa-selected-attachments");
  const icons = grid.locator(".qa-attachment-card-icon svg");
  await expect(icons).toHaveCount(formats.length);
  const colors = await icons.evaluateAll((nodes) =>
    nodes.map((node) => getComputedStyle(node).color),
  );
  expect(new Set(colors).size).toBe(formats.length);
  for (const [ext, , label] of formats) {
    const card = grid.getByRole("article", { name: "附件 资料." + ext });
    await expect(card.locator(".qa-attachment-card-meta")).toContainText(label);
  }
});

test("窄屏首问上传失败、重试和移除附件时输入区保持原位", async ({ page }) => {
  const { qa } = await setup(page);
  await page.setViewportSize({ width: 375, height: 667 });
  await page.goto("/qa");
  const editor = page.getByRole("textbox", { name: "输入问题" });
  const send = page.locator(".qa-send-button");
  const positions = async () => Promise.all([editor.boundingBox(), send.boundingBox()]);
  await editor.fill("请总结这份笔记");
  const attach = page.getByRole("button", { name: "添加附件" });
  const usage = page.getByRole("button", { name: /上下文用量/ });
  await expect(usage).toHaveCount(0);
  await expect(attach).toHaveCSS("background-color", "rgba(0, 0, 0, 0)");
  const initial = await positions();
  qa.failNextUpload();
  await page.locator("input[type=file]").setInputFiles({
    name: "notes.txt",
    mimeType: "text/plain",
    buffer: Buffer.from("notes"),
  });
  const retry = page.locator(".qa-upload-item").getByRole("button", { name: "重试" });
  await expect(retry).toBeVisible();
  expect(await positions()).toEqual(initial);
  await retry.click();
  const remove = page.getByRole("button", { name: "移除附件 notes.txt" });
  await expect(remove).toBeInViewport();
  await expect(remove.locator("svg")).toBeVisible();
  const strip = page.locator(".qa-selected-attachments");
  await expect(strip).not.toHaveAttribute("data-left");
  await expect(strip).not.toHaveAttribute("data-right");
  const filename = page.getByRole("link", { name: "打开附件 notes.txt" });
  await expect(filename).toHaveText("notes.txt");
  await expect(filename).toHaveAttribute("target", "_blank");
  await expect(filename).toHaveCSS("text-decoration-line", "none");
  await filename.hover();
  await expect(usage).toHaveCount(0);
  await expect(attach).toHaveCSS("background-color", "rgb(234, 243, 255)");
  await expect(filename).toHaveCSS("text-decoration-line", "underline");
  await filename.focus();
  await page.keyboard.press("Tab");
  await expect(remove).toBeFocused();
  expect(await positions()).toEqual(initial);
  await remove.click();
  await expect(remove).toHaveCount(0);
  await expect(editor).toHaveValue("请总结这份笔记");
  await expect(attach).toHaveCSS("background-color", "rgba(0, 0, 0, 0)");
  expect(await positions()).toEqual(initial);
});

test("选择和拖入文件均按服务端限额校验，超限不建会话", async ({ page }) => {
  const { qa } = await setup(page);
  await page.route("**/qa/capabilities", (route) =>
    route.fulfill({
      json: {
        configVersion: "b".repeat(64),
        generationOptionsCapabilities: {
          queryRewriteEnabledSupported: true,
          queryRewriteEnabledDefault: false,
          supportedThinkingLevels: ["OFF", "LOW", "MEDIUM", "HIGH"],
          defaultThinkingLevel: "MEDIUM",
          optionsVersion: "qa-generation-options-v2",
        },
        attachmentLimits: { maxCount: 1, maxBytes: 4 },
      },
    }),
  );
  await page.goto("/qa");
  const attach = page.getByRole("button", { name: "添加附件" });
  await attach.hover();
  await expect(page.getByRole("tooltip")).toContainText("最多 1 个，每个不超过 4 B");
  const chooser = page.waitForEvent("filechooser");
  await attach.click();
  await (
    await chooser
  ).setFiles({ name: "a.txt", mimeType: "text/plain", buffer: Buffer.from("12345") });
  await expect(page.getByRole("alert")).toContainText("单个附件不能超过 4 B");
  const transfer = await page.evaluateHandle(() => {
    const dt = new DataTransfer();
    for (const name of ["a.txt", "b.txt"]) dt.items.add(new File(["1234"], name));
    return dt;
  });
  await page
    .getByRole("textbox", { name: "输入问题" })
    .dispatchEvent("drop", { dataTransfer: transfer });
  await expect(page.getByRole("alert")).toContainText("最多添加 1 个附件");
  expect(qa.state.requests.some((item) => item.method === "POST")).toBe(false);
});

test("输入区拖入文件会校验类型，上传确认前阻止重复添加和发送", async ({ page }) => {
  const { qa } = await setup(page);
  await page.goto("/qa");
  const editor = page.getByRole("textbox", { name: "输入问题" });
  await editor.fill("请对照资料回答");
  const form = page.getByRole("form", { name: "提问输入区" });
  const transfer = await page.evaluateHandle(() => {
    const dt = new DataTransfer();
    dt.items.add(new File(["sample"], "notes.pdf", { type: "application/pdf" }));
    dt.items.add(new File(["image"], "photo.jpg", { type: "image/jpeg" }));
    return dt;
  });
  const unsupported = await page.evaluateHandle(() => {
    const dt = new DataTransfer();
    dt.items.add(new File(["sample"], "archive.zip", { type: "application/zip" }));
    return dt;
  });
  const hint = form.locator(".qa-attachment-hint");
  await form.getByRole("button", { name: "添加附件" }).hover();
  await expect(hint).toBeVisible();
  await editor.dispatchEvent("dragenter", { dataTransfer: transfer });
  await expect(form).toHaveClass(/is-dropping/);
  await expect(hint).toBeHidden();
  await editor.dispatchEvent("dragleave", { dataTransfer: transfer });
  await expect(form).not.toHaveClass(/is-dropping/);
  await editor.dispatchEvent("drop", { dataTransfer: unsupported });
  await expect(form.getByRole("alert")).toContainText("已跳过不支持的文件");
  expect(qa.state.requests.some((item) => item.method === "POST")).toBe(false);
  const release = qa.holdUpload();
  await editor.dispatchEvent("dragover", { dataTransfer: transfer });
  await editor.dispatchEvent("drop", { dataTransfer: transfer });
  await expect(form).not.toHaveClass(/is-dropping/);
  await expect(form.getByRole("button", { name: "添加附件" })).toBeDisabled();
  await expect(form.getByRole("button", { name: "附件上传中…" })).toBeDisabled();
  await form.dispatchEvent("drop", { dataTransfer: transfer });
  release();
  await expect(form.getByRole("link", { name: "打开附件 notes.pdf" })).toBeVisible();
  await expect(form.getByRole("link", { name: "打开附件 photo.jpg" })).toBeVisible();
  await expect(editor).toHaveValue("请对照资料回答");
  await expect(form.getByRole("button", { name: "发送", exact: true })).toBeEnabled();
  expect(
    qa.state.requests.filter(
      (item) => item.method === "POST" && item.pathname.endsWith("/attachments/uploads"),
    ),
  ).toHaveLength(2);
  await transfer.dispose();
  await unsupported.dispose();
});
