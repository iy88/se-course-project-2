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

async function openPicker(page) {
  await page.route(/\/api\/v1\/courses\/[^/]+\/draft\/material-options\?/u, (route) => {
    const url = new URL(route.request().url());
    const keyword = url.searchParams.get("keyword") ?? "";
    const filtered = DEFAULT_ITEMS.filter((item) => item.fileName.includes(keyword));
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
