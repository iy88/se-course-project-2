import { createServer } from "node:http";
import { expect, test } from "@playwright/test";
import { createCourseAuthoringDouble } from "./support/course-authoring-api.mjs";
import { createAccountDouble } from "./support/fake-account-api.mjs";
import { chooseMaterial, showSource, signIn } from "./support/course-editor.mjs";

async function openEditor(page) {
  const account = createAccountDouble();
  await account.attach(page);
  const courses = createCourseAuthoringDouble();
  await courses.attach(page);
  await signIn(page);
  const courseId = courses.courseIds.draft;
  await page.goto(`/teacher/courses/${courseId}/sections/${courses.sectionId}`);
  return { courses, courseId };
}

test("源码区标出不支持的原始 HTML 并在保存时拒绝且保留未保存内容", async ({ page }) => {
  const { courses, courseId } = await openEditor(page);
  await showSource(page);
  const source = page.getByLabel("Markdown 源码");
  const rawHtml = '## 标题\n\n<div>不能保存</div>\n\n::material{ref="r1"}\n';
  await source.fill(rawHtml);
  await expect(page.getByRole("button", { name: "源码" })).toHaveAttribute("aria-pressed", "true");
  const reason = page.locator("#wysiwyg-unavailable-reason");
  await expect(reason).toContainText("原始 HTML");
  await expect(reason).toContainText("请改用 Markdown，图片、PDF 或附件请用‘插入资料’");
  await expect(source).toHaveValue(rawHtml);
  const revisionBefore = courses.state.drafts.get(courseId).draftRevision;
  await page.getByRole("button", { name: "保存小节正文" }).click();
  await expect(page.getByRole("alert")).toContainText("保存已取消");
  await expect(source).toHaveValue(rawHtml);
  await expect(page.getByText("小节正文已保存。")).toHaveCount(0);
  expect(courses.state.drafts.get(courseId).draftRevision).toBe(revisionBefore);
  expect(courses.state.bodies.get(courses.sectionId).bodyMarkdown).not.toContain("<div>");
});

test("代码示例中的 HTML 可保存并按纯文本预览", async ({ page }) => {
  const { courses } = await openEditor(page);
  await showSource(page);
  const source = page.getByLabel("Markdown 源码");
  const example = '<img src="data:image/png;base64,…">';
  const markdown = [
    "## 示例",
    "",
    "行内示例：`" + example + "`。",
    "",
    "```html",
    "<script>alert(1)</script>",
    example,
    "```",
    "",
    '::material{ref="r1"}',
    "",
  ].join("\n");
  await source.fill(markdown);
  await expect(page.locator("#wysiwyg-unavailable-reason")).toHaveCount(0);
  await expect(source).toHaveValue(markdown);
  await page.getByRole("button", { name: "保存小节正文" }).click();
  await expect(page.getByText("小节正文已保存。")).toBeVisible();
  const saved = courses.state.bodies.get(courses.sectionId);
  expect(saved.bodyMarkdown).toBe(markdown);
  expect(saved.references).toHaveLength(1);
  await page.getByRole("button", { name: "预览" }).click();
  const preview = page.locator(".section-editor .markdown-preview");
  await expect(preview.locator("script, code img")).toHaveCount(0);
  await expect(preview.locator("p code")).toHaveText(example);
  await expect(preview.locator("pre code")).toHaveText("<script>alert(1)</script>\n" + example);
  await expect(preview.locator(".markdown-material-card")).toContainText("图片");
});

test("所见即所得插入资料切换源码与预览保存不丢引用", async ({ page }) => {
  const { courses } = await openEditor(page);
  const editor = page.locator(".wysiwyg-editor");
  await expect(editor).toBeVisible();
  await editor.getByText("这是第一节正文。").click();
  await page.keyboard.press("End");
  await chooseMaterial(page, "课程讲义.pdf");
  await expect(page.locator(".material-node")).toHaveCount(2);
  await page.getByRole("button", { name: "源码" }).click();
  const source = page.getByLabel("Markdown 源码");
  const sourceValue = await source.inputValue();
  const markerIds = [...sourceValue.matchAll(/::material\{ref="([^"]+)"\}/gu)].map(
    (match) => match[1],
  );
  expect(markerIds).toContain("r1");
  expect(markerIds).toHaveLength(2);
  const newReferenceId = markerIds.find((id) => id !== "r1");
  await expect(page.locator(".reference-list")).toContainText("课程讲义.pdf");
  await page.getByRole("button", { name: "预览" }).click();
  const preview = page.locator(".section-editor .markdown-preview");
  await expect(preview.locator(".markdown-material-card")).toHaveCount(2);
  await expect(preview.locator(".markdown-material-image")).toBeVisible();
  await expect(preview).toContainText("保存小节正文后可预览或打开资料。");
  await page.getByRole("button", { name: "保存小节正文" }).click();
  await expect(page.getByText("小节正文已保存。")).toBeVisible();
  const saved = courses.state.bodies.get(courses.sectionId);
  await preview
    .locator(".markdown-material-card")
    .filter({ hasText: "PDF" })
    .scrollIntoViewIfNeeded();
  await expect(preview.locator("iframe.markdown-material-pdf")).toBeVisible();
  expect(saved.bodyMarkdown).toBe(sourceValue);
  expect(saved.references).toHaveLength(2);
  expect(saved.references.map((reference) => reference.referenceId)).toEqual(
    expect.arrayContaining(["r1", newReferenceId]),
  );
});

test("草稿图片与 PDF 被拒绝时只显示中文提示，恢复后可重新预览", async ({ page }) => {
  await openEditor(page);
  const editor = page.locator(".wysiwyg-editor");
  await editor.getByText("这是第一节正文。").click();
  await page.keyboard.press("End");
  await chooseMaterial(page, "课程讲义.pdf");
  const routePattern = "**/references/*/preview?*";
  await page.route(routePattern, (route) =>
    route.fulfill({
      status: 403,
      json: { code: "MATERIAL_NOT_MAINTAINED", traceId: "private-id" },
    }),
  );
  await page.getByRole("button", { name: "保存小节正文" }).click();
  await expect(page.getByText("小节正文已保存。")).toBeVisible();
  for (const mode of ["所见即所得", "预览"]) {
    await page.getByRole("button", { name: mode, exact: true }).click();
    const cards = page.locator(".markdown-material-card");
    await cards.filter({ hasText: "PDF" }).scrollIntoViewIfNeeded();
    await expect(cards.getByRole("alert")).toHaveText([/无法预览此资料/u, /无法预览此资料/u]);
    await expect(cards.locator("iframe, a")).toHaveCount(0);
    await expect(page.locator("body")).not.toContainText(/MATERIAL_NOT_MAINTAINED|private-id/u);
  }
  await page.unroute(routePattern);
  await page.getByRole("button", { name: "所见即所得" }).click();
  await expect(editor.locator(".markdown-material-image")).toBeVisible();
  await editor
    .locator(".markdown-material-card")
    .filter({ hasText: "PDF" })
    .scrollIntoViewIfNeeded();
  await expect(editor.locator("iframe")).toHaveAttribute("src", /[/]preview[?]/u);
  await expect(editor.getByRole("button", { name: "在新窗口打开 PDF" })).toBeEnabled();
});

test("屏外 PDF 按需读取，新窗口在旧签名过期后重新鉴权并处理撤权", async ({ page }) => {
  await page.setViewportSize({ width: 1280, height: 600 });
  const { courses } = await openEditor(page);
  const body = courses.state.bodies.get(courses.sectionId);
  body.bodyMarkdown = "正文段落。\n\n".repeat(50) + '::material{ref="r1"}\n';
  body.references[0].displayMode = "PDF";
  body.references[0].logicalFileId = courses.materials[1].logicalFileId;
  let expired = false;
  let denied = false;
  let grants = 0;
  const ranges = [];
  const documents = [];
  const storage = createServer((request, response) => {
    response.setHeader("Access-Control-Allow-Origin", "*");
    if (expired && request.url === "/lecture.pdf") {
      response.writeHead(403);
      response.end("Expired");
      return;
    }
    response.setHeader("Content-Type", "application/pdf");
    if (request.headers["sec-fetch-dest"] === "empty") {
      ranges.push(request.headers.range);
      response.writeHead(206, { "Content-Length": 5, "Content-Range": "bytes 0-4/104857600" });
      response.end("%PDF-");
    } else {
      documents.push(request.url);
      response.end("%PDF-1.4\n%%EOF");
    }
  });
  await new Promise((resolve) => storage.listen(0, "127.0.0.1", resolve));
  try {
    const target = `http://127.0.0.1:${storage.address().port}/lecture.pdf`;
    const fresh = target + "?grant=2";
    await page.route("**/references/*/preview?*", (route) => {
      grants++;
      if (denied) return route.fulfill({ status: 403, json: { code: "FORBIDDEN" } });
      return route.fulfill({ status: 302, headers: { location: expired ? fresh : target } });
    });
    await page.reload();
    const placeholder = page.getByText("正在加载 PDF…");
    await expect(placeholder).toBeAttached();
    await expect(placeholder).not.toBeInViewport();
    expect(ranges).toEqual([]);
    await placeholder.scrollIntoViewIfNeeded();
    await expect(page.locator("iframe.markdown-material-pdf")).toHaveAttribute("src", target);
    expect(ranges).toEqual(["bytes=0-4"]);
    expired = true;
    const button = page.getByRole("button", { name: "在新窗口打开 PDF" });
    const popup = page.waitForEvent("popup");
    await button.click();
    const tab = await popup;
    await expect.poll(() => documents).toContain("/lecture.pdf?grant=2");
    expect(grants).toBe(2);
    expect(ranges).toEqual(["bytes=0-4", "bytes=0-4"]);
    await tab.close();

    denied = true;
    await button.click();
    await expect(page.getByRole("alert")).toContainText("无法打开 PDF");
    await expect.poll(() => page.context().pages().length).toBe(1);
    expect(grants).toBe(3);
    expect(ranges).toHaveLength(2);
  } finally {
    storage.close();
  }
});
