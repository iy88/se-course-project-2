import { mkdirSync } from "node:fs";
import { resolve } from "node:path";
import { expect, test } from "@playwright/test";

const LOGICAL_A = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa";
const LOGICAL_B = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb";

const DEFAULT_ITEMS = [
  {
    materialId: "11111111-1111-4111-8111-111111111111",
    logicalFileId: LOGICAL_A,
    fileName: "操作系统讲义.pdf",
    mediaType: "application/pdf",
  },
  {
    materialId: "33333333-3333-4333-8333-333333333333",
    logicalFileId: LOGICAL_B,
    fileName: "数据结构示例.docx",
    mediaType: "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
  },
];

const NARROW_ITEMS = [
  {
    materialId: "11111111-1111-4111-8111-111111111111",
    logicalFileId: LOGICAL_A,
    fileName: "操作系统课程设计综合实验指导书（2026年修订版）.pdf",
    mediaType: "application/pdf",
  },
  {
    materialId: "33333333-3333-4333-8333-333333333333",
    logicalFileId: LOGICAL_B,
    fileName: "数据结构与算法分析课程作业参考答案及评分细则.docx",
    mediaType: "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
  },
];

async function openPicker(page, items = DEFAULT_ITEMS) {
  await page.route(/\/api\/v1\/courses\/[^/]+\/draft\/material-options\?/u, (route) => {
    const url = new URL(route.request().url());
    const keyword = url.searchParams.get("keyword") ?? "";
    const filtered = items.filter((item) => item.fileName.includes(keyword));
    return route.fulfill({
      json: {
        items: keyword === "不存在" ? [] : filtered,
        total: filtered.length,
        page: 1,
        size: 20,
      },
    });
  });
  await page.goto("/");
  await expect(page.getByRole("dialog", { name: "插入资料" })).toBeVisible();
}

async function mockUploadProgressAndFailure(page) {
  // The signed storage PUT uses XMLHttpRequest; hold it open so progress and failure states
  // stay deterministic while capturing both viewports.
  await page.addInitScript(() => {
    const nativeOpen = XMLHttpRequest.prototype.open;
    const nativeSend = XMLHttpRequest.prototype.send;
    const storageRequests = new WeakSet();
    let activeUpload;
    XMLHttpRequest.prototype.open = function (method, url, ...rest) {
      if (String(url).startsWith("https://storage.example.test/")) {
        storageRequests.add(this);
      }
      return nativeOpen.call(this, method, url, ...rest);
    };
    XMLHttpRequest.prototype.send = function (body) {
      if (!storageRequests.has(this)) return nativeSend.call(this, body);
      activeUpload = this;
      const control = {
        progress(loaded, total) {
          activeUpload.upload.onprogress?.({
            lengthComputable: true,
            loaded,
            total,
          });
        },
        finish(status) {
          Object.defineProperty(activeUpload, "status", { value: status, configurable: true });
          activeUpload.onload?.();
        },
      };
      window.pickerUploadControl = control;
      window.setTimeout(() => control.progress(45, 100), 0);
    };
  });
  await page.route(/\/api\/v1\/materials$/u, (route) => {
    const body = route.request().postDataJSON();
    return route.fulfill({
      status: 201,
      json: {
        materialId: "44444444-4444-4444-8444-444444444444",
        versionId: "55555555-5555-4555-8555-555555555555",
        upload: {
          fileId: "66666666-6666-4666-8666-666666666666",
          fileName: body.file.fileName,
          uploadId: "77777777-7777-4777-8777-777777777777",
          putUrl: "https://storage.example.test/put/picker-screenshot",
          requiredHeaders: { "Content-Type": "application/pdf" },
          expiresAt: "2026-12-16T04:25:00Z",
        },
      },
    });
  });
  await page.route(/\/api\/v1\/material-files\/[^/]+\/confirm$/u, (route) =>
    route.fulfill({
      status: 503,
      json: { code: "UPLOAD_CONFIRM_FAILED", message: "确认上传失败，请重试。" },
    }),
  );
}

test("chooses an existing confirmed material and returns its stable logical file id", async ({
  page,
}) => {
  await openPicker(page);
  const panel = page.getByRole("tabpanel", { name: "选择已有资料" });
  await expect(panel.getByText("操作系统讲义.pdf")).toBeVisible();
  await expect(panel.getByText("数据结构示例.docx")).toBeVisible();
  await expect(panel.getByText("PDF", { exact: true })).toBeVisible();
  await expect(panel.getByText("Word 文档", { exact: true })).toBeVisible();
  await expect(panel.getByText("application/pdf", { exact: true })).toHaveCount(0);
  await panel.getByRole("button", { name: "插入", exact: true }).first().click();
  const inserted = page.getByRole("list", { name: "已插入资料" });
  await expect(inserted).toContainText("操作系统讲义.pdf");
  await expect(inserted).toContainText(`逻辑文件 ${LOGICAL_A}`);
});

test("tabs expose selected state and switch with the keyboard", async ({ page }) => {
  await openPicker(page);
  const existing = page.getByRole("tab", { name: "选择已有资料" });
  const upload = page.getByRole("tab", { name: "上传新资料" });
  await expect(existing).toHaveAttribute("aria-selected", "true");
  await expect(existing).toHaveAttribute("tabindex", "0");
  await expect(upload).toHaveAttribute("aria-selected", "false");
  await expect(upload).toHaveAttribute("tabindex", "-1");
  await expect(page.getByRole("tabpanel", { name: "选择已有资料" })).toBeVisible();
  await expect(page.getByRole("tabpanel", { name: "上传新资料" })).toBeHidden();

  await existing.focus();
  await page.keyboard.press("ArrowRight");
  await expect(upload).toBeFocused();
  await expect(upload).toHaveAttribute("aria-selected", "true");
  await expect(existing).toHaveAttribute("aria-selected", "false");
  await expect(upload).toHaveAttribute("tabindex", "0");
  await expect(page.getByRole("tabpanel", { name: "上传新资料" })).toBeVisible();

  const focusRing = await upload.evaluate((element) => {
    const style = getComputedStyle(element);
    return { outlineStyle: style.outlineStyle, outlineWidth: style.outlineWidth };
  });
  expect(focusRing).toEqual({ outlineStyle: "solid", outlineWidth: "2px" });

  await page.keyboard.press("Home");
  await expect(existing).toBeFocused();
  await expect(existing).toHaveAttribute("aria-selected", "true");
  await page.keyboard.press("End");
  await expect(upload).toBeFocused();
  await page.keyboard.press("ArrowLeft");
  await expect(existing).toBeFocused();
});

test("keeps two distinct rows aligned without overflow at 390px and 320px", async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 844 });
  await openPicker(page, NARROW_ITEMS);
  const dialog = page.getByRole("dialog", { name: "插入资料" });
  const rows = dialog.locator(".material-picker-row");
  await expect(rows).toHaveCount(2);
  await expect(rows.nth(0).locator(".material-picker-name")).toHaveText(NARROW_ITEMS[0].fileName);
  await expect(rows.nth(1).locator(".material-picker-name")).toHaveText(NARROW_ITEMS[1].fileName);
  await expect(rows.nth(0).locator(".material-picker-meta")).toHaveText("PDF");
  await expect(rows.nth(1).locator(".material-picker-meta")).toHaveText("Word 文档");

  for (const width of [390, 320]) {
    await page.setViewportSize({ width, height: 720 });
    await expect(rows.nth(1)).toBeVisible();

    const overflow = await page.evaluate(() => {
      const dialogElement = document.querySelector(".material-picker-dialog");
      return {
        document: document.documentElement.scrollWidth - document.documentElement.clientWidth,
        dialog: dialogElement ? dialogElement.scrollWidth - dialogElement.clientWidth : 0,
      };
    });
    expect(overflow.document).toBeLessThanOrEqual(0);
    expect(overflow.dialog).toBeLessThanOrEqual(0);

    const layout = await rows.evaluateAll((elements) =>
      elements.map((element) => {
        const row = element.getBoundingClientRect();
        const name = element.querySelector(".material-picker-name")?.getBoundingClientRect();
        const meta = element.querySelector(".material-picker-meta")?.getBoundingClientRect();
        const action = element.querySelector(".material-picker-action")?.getBoundingClientRect();
        return {
          row: { top: row.top, right: row.right, left: row.left, bottom: row.bottom },
          name: name
            ? { left: name.left, right: name.right, top: name.top, bottom: name.bottom }
            : null,
          meta: meta
            ? { left: meta.left, right: meta.right, top: meta.top, bottom: meta.bottom }
            : null,
          action: action ? { left: action.left, right: action.right } : null,
        };
      }),
    );
    expect(layout).toHaveLength(2);
    expect(layout[1].row.top).toBeGreaterThanOrEqual(layout[0].row.bottom - 0.5);
    for (const item of layout) {
      expect(item.name).not.toBeNull();
      expect(item.meta).not.toBeNull();
      expect(item.action).not.toBeNull();
      expect(item.name.left).toBeGreaterThanOrEqual(item.row.left);
      expect(item.name.right).toBeLessThanOrEqual(item.row.right);
      expect(item.meta.left).toBeGreaterThanOrEqual(item.row.left);
      expect(item.meta.right).toBeLessThanOrEqual(item.row.right);
      expect(Math.abs(item.meta.left - item.name.left)).toBeLessThanOrEqual(1);
      expect(item.meta.top).toBeGreaterThanOrEqual(item.name.bottom - 0.5);
      expect(item.action.left).toBeGreaterThanOrEqual(item.row.left);
      expect(item.action.right).toBeLessThanOrEqual(item.row.right);
    }

    const buttons = await dialog
      .getByRole("button", { name: "插入", exact: true })
      .evaluateAll((elements) =>
        elements.map((element) => {
          const box = element.getBoundingClientRect();
          return { left: box.left, right: box.right };
        }),
      );
    expect(buttons).toHaveLength(2);
    expect(Math.abs(buttons[0].right - buttons[1].right)).toBeLessThanOrEqual(1);
    for (const [index, button] of buttons.entries()) {
      expect(Math.abs(button.right - layout[index].action.right)).toBeLessThanOrEqual(1);
      expect(button.left).toBeGreaterThanOrEqual(layout[index].row.left);
      expect(button.right).toBeLessThanOrEqual(layout[index].row.right);
    }

    const existingTab = page.getByRole("tab", { name: "选择已有资料" });
    await expect(existingTab).toHaveAttribute("aria-selected", "true");
    const selectedStyle = await existingTab.evaluate((element) => {
      const style = getComputedStyle(element);
      return { background: style.backgroundColor, color: style.color, shadow: style.boxShadow };
    });
    expect(selectedStyle.background).toBe("rgb(234, 243, 255)");
    expect(selectedStyle.color).toBe("rgb(6, 69, 173)");
    expect(selectedStyle.shadow).not.toBe("none");
  }
});

test("uploads a new material and inserts the confirmed file into the host", async ({ page }) => {
  await openPicker(page);
  await page.route(/\/api\/v1\/materials$/u, (route) => {
    const body = route.request().postDataJSON();
    return route.fulfill({
      status: 201,
      json: {
        materialId: "44444444-4444-4444-8444-444444444444",
        versionId: "55555555-5555-4555-8555-555555555555",
        upload: {
          fileId: "66666666-6666-4666-8666-666666666666",
          fileName: body.file.fileName,
          uploadId: "77777777-7777-4777-8777-777777777777",
          putUrl: "https://storage.example.test/put/picker-file",
          requiredHeaders: { "Content-Type": "application/pdf" },
          expiresAt: "2026-12-16T04:25:00Z",
        },
      },
    });
  });
  await page.route("https://storage.example.test/put/**", (route) =>
    route.fulfill({ status: 200, body: "" }),
  );
  await page.route(/\/api\/v1\/material-files\/[^/]+\/confirm$/u, (route) =>
    route.fulfill({ json: { fileId: "66666666-6666-4666-8666-666666666666" } }),
  );
  const uploadTab = page.getByRole("tab", { name: "上传新资料" });
  await uploadTab.click();
  await expect(uploadTab).toHaveAttribute("aria-selected", "true");
  await expect(page.getByRole("tab", { name: "选择已有资料" })).toHaveAttribute(
    "aria-selected",
    "false",
  );
  const panel = page.getByRole("tabpanel", { name: "上传新资料" });
  await panel.locator('input[type="file"]').setInputFiles({
    name: "new-notes.pdf",
    mimeType: "application/pdf",
    buffer: Buffer.from("%PDF-1.4 picker upload"),
  });
  await panel.getByRole("button", { name: "上传并插入" }).click();
  await expect(panel.getByText("已确认并插入")).toBeVisible({ timeout: 20_000 });
  await page.getByRole("button", { name: "关闭" }).click();
  const inserted = page.getByRole("list", { name: "已插入资料" });
  await expect(inserted).toContainText("new-notes.pdf");
  await expect(inserted).toContainText("逻辑文件 44444444-4444-4444-8444-444444444444");
});

// Review screenshots stay out of version control; opt in with PICKER_SCREENSHOTS=1.
test("captures desktop and mobile picker screenshots when enabled", async ({ page }) => {
  test.skip(
    process.env.PICKER_SCREENSHOTS !== "1",
    "Set PICKER_SCREENSHOTS=1 to write review screenshots.",
  );
  const outputDirectory = resolve("test-results", "screens");
  mkdirSync(outputDirectory, { recursive: true });
  await mockUploadProgressAndFailure(page);
  await openPicker(page);
  const dialog = page.getByRole("dialog", { name: "插入资料" });
  for (const [name, width, height] of [
    ["material-picker-desktop", 1280, 800],
    ["material-picker-mobile-390", 390, 844],
    ["material-picker-mobile-320", 320, 720],
  ]) {
    await page.setViewportSize({ width, height });
    await expect(dialog).toBeVisible();
    await page.screenshot({
      path: resolve(outputDirectory, `${name}.png`),
      fullPage: false,
      animations: "disabled",
    });
  }
  await page.setViewportSize({ width: 390, height: 844 });
  await page.getByRole("tab", { name: "上传新资料" }).click();
  await expect(page.getByRole("tabpanel", { name: "上传新资料" })).toBeVisible();
  for (const [name, width, height] of [
    ["material-picker-upload-desktop", 1280, 800],
    ["material-picker-upload-mobile-390", 390, 844],
  ]) {
    await page.setViewportSize({ width, height });
    await page.screenshot({
      path: resolve(outputDirectory, `${name}.png`),
      fullPage: false,
      animations: "disabled",
    });
  }
  const uploadPanel = page.getByRole("tabpanel", { name: "上传新资料" });
  await uploadPanel.locator('input[type="file"]').setInputFiles({
    name: "progress-notes.pdf",
    mimeType: "application/pdf",
    buffer: Buffer.from("%PDF-1.4 picker progress screenshot"),
  });
  await uploadPanel.getByRole("button", { name: "上传并插入" }).click();
  const uploadStatus = uploadPanel.getByRole("status");
  await expect(uploadStatus).toContainText("正在上传到存储（45%）");
  await expect(uploadStatus).toBeVisible();
  for (const [name, width, height] of [
    ["material-picker-upload-progress-desktop", 1280, 800],
    ["material-picker-upload-progress-mobile-390", 390, 844],
  ]) {
    await page.setViewportSize({ width, height });
    await expect(uploadStatus).toContainText("正在上传到存储（45%）");
    await expect(uploadStatus).toBeVisible();
    await page.screenshot({
      path: resolve(outputDirectory, `${name}.png`),
      fullPage: false,
      animations: "disabled",
    });
  }
  await page.evaluate(() => window.pickerUploadControl.finish(200));
  await expect(uploadStatus).toContainText("上传未完成：确认上传失败，请重试。");
  await expect(uploadStatus).toBeVisible();
  const retryButton = uploadPanel.getByRole("button", { name: "重试此项" });
  await expect(retryButton).toBeVisible();
  for (const [name, width, height] of [
    ["material-picker-upload-failed-desktop", 1280, 800],
    ["material-picker-upload-failed-mobile-390", 390, 844],
  ]) {
    await page.setViewportSize({ width, height });
    await expect(uploadStatus).toContainText("上传未完成：确认上传失败，请重试。");
    await expect(uploadStatus).toBeVisible();
    await expect(retryButton).toBeVisible();
    await page.screenshot({
      path: resolve(outputDirectory, `${name}.png`),
      fullPage: false,
      animations: "disabled",
    });
  }
});
