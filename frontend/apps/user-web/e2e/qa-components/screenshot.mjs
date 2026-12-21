import { createServer } from "node:http";
import assert from "node:assert/strict";
import { createReadStream, existsSync, mkdirSync, statSync } from "node:fs";
import { extname, join, normalize, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { chromium } from "@playwright/test";

const here = fileURLToPath(new URL(".", import.meta.url));
const dist = resolve(here, "../../dist");
const output = resolve(here, "../../../../../docs/design/evidence/i03-02");
const host = "127.0.0.1";
const port = 3104;
const base = `http://${host}:${port}`;
const mime = {
  ".html": "text/html; charset=utf-8",
  ".js": "text/javascript; charset=utf-8",
  ".css": "text/css; charset=utf-8",
  ".svg": "image/svg+xml",
  ".png": "image/png",
  ".webp": "image/webp",
  ".json": "application/json",
};

const server = createServer((request, response) => {
  const raw = (request.url ?? "/").split("?")[0];
  const relative = raw === "/" ? "/index.html" : raw;
  const target = normalize(join(dist, decodeURIComponent(relative)));
  if (!target.startsWith(dist) || !existsSync(target) || !statSync(target).isFile()) {
    response.writeHead(404).end("not found");
    return;
  }
  response.writeHead(200, {
    "Content-Type": mime[extname(target)] ?? "application/octet-stream",
    "Cache-Control": "no-store",
  });
  createReadStream(target).pipe(response);
});

await new Promise((resolveListen) => server.listen(port, host, resolveListen));
mkdirSync(output, { recursive: true });
const browser = await chromium.launch();
try {
  const desktop = await browser.newContext({ viewport: { width: 1440, height: 1180 } });
  const page = await desktop.newPage();
  await page.goto(base, { waitUntil: "networkidle" });
  await page.locator(".qa-attachment-card").first().waitFor();
  await page.locator(".qa-citation-open").waitFor();
  assert.match(
    await page.locator(".qa-citation-open").getAttribute("href"),
    /^\/api\/v1\/qa\/sessions\/10000000-0000-4000-8000-000000000001\/answers\/50000000-0000-4000-8000-000000000001\/citations\/60000000-0000-4000-8000-000000000001\/open\?visitId=[0-9a-f-]{36}$/u,
  );
  assert.equal(
    await page
      .locator(".qa-attachment-card", { hasText: "线性表课堂笔记.pdf" })
      .getByRole("link")
      .getAttribute("href"),
    "/api/v1/qa/sessions/10000000-0000-4000-8000-000000000001/attachments/70000000-0000-4000-8000-000000000001/open",
  );
  assert.equal(await page.locator(".qa-attachment-card.is-expired").getByRole("link").count(), 0);
  const entryHrefs = await page
    .locator("[data-qa-entry]")
    .evaluateAll((items) => items.map((item) => item.getAttribute("href")));
  assert.ok(entryHrefs.includes("/qa?courseId=20000000-0000-4000-8000-000000000001"));
  assert.ok(
    entryHrefs.includes(
      "/qa?courseId=20000000-0000-4000-8000-000000000001&sectionId=30000000-0000-4000-8000-000000000001",
    ),
  );
  assert.ok(
    entryHrefs.includes(
      "/qa?courseId=20000000-0000-4000-8000-000000000001&materialVersionId=40000000-0000-4000-8000-000000000001",
    ),
  );
  await page.screenshot({ path: join(output, "qa-attachments-desktop.png"), fullPage: true });
  await page.locator(".qa-citation-list-item").nth(1).click();
  await page.locator(".qa-citation-availability.is-unavailable").waitFor();
  assert.equal(await page.locator(".qa-citation-open").count(), 0);
  await page.screenshot({
    path: join(output, "qa-citation-unavailable-desktop.png"),
    fullPage: true,
  });

  let uploadCount = 0;
  await page.route("**/api/v1/qa/sessions/*/attachments/uploads/*/confirm", async (route) => {
    const url = route.request().url();
    const uploadId = url.split("/").at(-2);
    await route.fulfill({
      status: 200,
      contentType: "application/json",
      body: JSON.stringify({
        attachmentId: "70000000-0000-4000-8000-000000000003",
        filename: "链表补充材料.pdf",
        mediaType: "application/pdf",
        sizeBytes: 1234,
        expiresAt: "2026-12-22T09:30:00Z",
        availability: "AVAILABLE",
        uploadId,
      }),
    });
  });
  await page.route("**/api/v1/qa/sessions/*/attachments/uploads", async (route) => {
    uploadCount += 1;
    await route.fulfill({
      status: 200,
      contentType: "application/json",
      body: JSON.stringify({
        uploadId: `80000000-0000-4000-8000-00000000000${uploadCount}`,
        putUrl: "https://oss.example/put",
        requiredHeaders: { "Content-Type": "application/pdf" },
        uploadExpiresAt: "2026-12-22T09:30:00Z",
      }),
    });
  });
  let putCount = 0;
  await page.route("https://oss.example/put", async (route) => {
    putCount += 1;
    await route.fulfill({ status: putCount === 1 ? 200 : 500, body: "" });
  });
  await page.locator("input[type=file]").setInputFiles({
    name: "链表补充材料.pdf",
    mimeType: "application/pdf",
    buffer: Buffer.from("%PDF-1.4 preview"),
  });
  await page.getByText("链表补充材料.pdf").waitFor();
  await page.locator("input[type=file]").setInputFiles({
    name: "会失败的附件.pdf",
    mimeType: "application/pdf",
    buffer: Buffer.from("%PDF-1.4 failed"),
  });
  await page.getByText("附件上传失败，请重试。").waitFor();
  await page.screenshot({
    path: join(output, "qa-upload-error-desktop.png"),
    fullPage: true,
  });
  await desktop.close();

  const mobile = await browser.newContext({
    viewport: { width: 390, height: 844 },
    deviceScaleFactor: 2,
  });
  const phone = await mobile.newPage();
  await phone.goto(base, { waitUntil: "networkidle" });
  await phone.locator(".qa-citation-panel").waitFor();
  await phone.screenshot({ path: join(output, "qa-citations-mobile.png") });
  await mobile.close();
} finally {
  await browser.close();
  await new Promise((resolveClose) => server.close(resolveClose));
}
console.log(`Screenshots written to ${output}`);
