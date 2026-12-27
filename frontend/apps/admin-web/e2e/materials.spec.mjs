import { expect, test } from "@playwright/test";
import { mockAdminApi } from "./support/admin-api.mjs";
import { MATERIAL_IDS, mockMaterialApi } from "./support/material-api.mjs";

const PUBLICATION_ROWS = [
  {
    materialId: "91111111-1111-4111-8111-111111111111",
    name: "发布失败讲义",
    versionId: "92222222-2222-4222-8222-222222222222",
    versionStatus: "PUBLICATION_FAILED",
    activeVersionId: null,
    activeVersionNo: null,
    updatedAt: "2026-12-11T04:25:00Z",
  },
  {
    materialId: "93333333-3333-4333-8333-333333333333",
    name: "发布失效讲义",
    versionId: "94444444-4444-4444-8444-444444444444",
    versionStatus: "PUBLICATION_INVALIDATED",
    activeVersionId: null,
    activeVersionNo: null,
    updatedAt: "2026-12-11T04:25:00Z",
  },
];

async function mockPublicationWorkbench(page) {
  await page.route(/\/api\/v1\/materials\/management(?:\?.*)?$/u, (route) => {
    if (route.request().method() !== "GET") {
      return route.fallback();
    }
    return route.fulfill({
      status: 200,
      json: { items: PUBLICATION_ROWS, total: PUBLICATION_ROWS.length, page: 1, size: 20 },
    });
  });
}

async function openMaterials(page, query = "", prepare) {
  const server = await mockAdminApi(page);
  server.signInAs("ADMIN");
  await mockMaterialApi(page);
  await page.route("https://storage.example.test/**", (route) =>
    route.fulfill({ status: 200, body: "" }),
  );
  await page.route("**/material-versions/*/preview?*", (route) =>
    route.fulfill({
      status: 206,
      contentType: "application/pdf",
      headers: { "content-length": "5", "content-range": "bytes 0-4/1000" },
      body: "%PDF-",
    }),
  );
  await prepare?.(page);
  await page.goto(`/materials${query}`);
  return server;
}

test("按邮箱变更维护人，切换角色清空已选账号", async ({ page }) => {
  const server = await openMaterials(page);
  await page.route("**/materials/*/maintainer", (route) =>
    route.fulfill({ json: { accountId: server.accountIds.admin, displayName: "示例管理员" } }),
  );
  await page.getByRole("link", { name: "示例讲义", exact: true }).click();
  await page.getByRole("button", { name: "变更维护人" }).click();
  const dialog = page.getByRole("dialog");
  await dialog.getByLabel("新维护人").selectOption(server.accountIds.teacher);
  await dialog.getByLabel("账号角色").selectOption("ADMIN");
  const submit = dialog.getByRole("button", { name: "变更维护人" });
  await expect(submit).toBeDisabled();
  await dialog.getByLabel("按邮箱或昵称搜索").fill("admin@example.test");
  await dialog.getByLabel("新维护人").selectOption({ label: "示例管理员（admin@example.test）" });
  await dialog.getByLabel("变更理由").fill("管理员接手");
  const changed = page.waitForRequest("**/materials/*/maintainer");
  await submit.click();
  expect((await changed).postDataJSON()).toEqual({
    accountId: server.accountIds.admin,
    reason: "管理员接手",
  });
});

async function checkMaterialDialogs(page) {
  for (const action of ["变更维护人", "上传新版本", "撤下"]) {
    await page.getByRole("button", { name: action, exact: true }).click();
    const dialog = page.getByRole("dialog");
    await expect(dialog.getByRole("heading", { name: action })).toBeVisible();
    await expect(dialog).toContainText("示例讲义");
    if (action !== "上传新版本") {
      const field = dialog.getByLabel(action === "撤下" ? "撤下原因" : "变更理由");
      const submit = dialog.getByRole("button", {
        name: action === "撤下" ? "发起撤下申请" : action,
      });
      // Account choices load asynchronously. Measure both elements in the same frame.
      await expect(field).toBeVisible();
      await expect(submit).toBeVisible();
      const gap = await dialog.evaluate((el) => {
        const input = el.querySelector(".reject-panel .field:last-of-type input, textarea");
        const button = el.querySelector(".actions button");
        return button.getBoundingClientRect().top - input.getBoundingClientRect().bottom;
      });
      expect(gap).toBeGreaterThanOrEqual(0);
      expect(gap).toBeLessThan(32);
    }
    await page.keyboard.press("Escape");
    await expect(dialog).toHaveCount(0);
  }
}

test.describe("资料工作台", () => {
  test("列表展示资料并把筛选写进地址", async ({ page }) => {
    await openMaterials(page);
    await expect(page.getByRole("heading", { name: "资料管理", level: 1 })).toBeVisible();
    await expect(page.locator("tbody tr")).toHaveCount(2);
    await expect(page.locator("tbody tr").first()).toContainText("示例讲义");
    await expect(page.locator("tbody tr").first()).toContainText("第 1 版");
    await expect(page.getByRole("columnheader", { name: "当前可用版本" })).toBeVisible();

    await expect(page.getByRole("tab")).toHaveText(["待审", "资料列表"]);
    await page.getByRole("tab", { name: "待审" }).click();
    await expect(page.getByRole("tab", { selected: true })).toHaveText("待审");
    await page.getByRole("tab", { name: "资料列表" }).click();
    await expect(page.getByRole("tab", { selected: true })).toHaveText("资料列表");
    const row = page.locator("tbody tr").first();
    await expect(row.getByRole("button", { name: /变更维护人|上传新版本/ })).toHaveCount(0);
    await row.getByRole("button", { name: "撤下" }).click();
    await expect(page.getByRole("dialog")).toContainText("发起撤下申请");
    await page.keyboard.press("Escape");
    await row.getByRole("link", { name: "示例讲义" }).click();
    await expect(page.getByRole("heading", { name: "资料详情" })).toBeVisible();
    await expect(page.locator("iframe")).toHaveAttribute(
      "src",
      `${new URL(page.url()).origin}/api/v1/material-versions/${MATERIAL_IDS.versionAvailable}/preview?fileId=${MATERIAL_IDS.fileAvailable}`,
    );
    await checkMaterialDialogs(page);
    await page.getByRole("link", { name: "返回资料列表" }).click();
    const requests = [];
    page.on("request", (request) => {
      if (new URL(request.url()).pathname.endsWith("/materials/management")) {
        requests.push(request.url());
      }
    });
    await page.getByLabel("最新版本状态").selectOption("AVAILABLE");
    await page.getByRole("button", { name: "查询" }).click();
    await expect(page).toHaveURL(/versionStatus=AVAILABLE/);
    await expect.poll(() => requests.length).toBeGreaterThan(0);
    const sent = new URL(requests.at(-1));
    expect(sent.searchParams.get("status")).toBe("AVAILABLE");
    expect(sent.searchParams.get("page")).toBe("1");
  });

  test("发布失败与发布失效展示中文标签且仅失败态提供重试", async ({ page }) => {
    const retries = [];
    await openMaterials(page, "", async (target) => {
      await mockPublicationWorkbench(target);
      await target.route(
        /\/api\/v1\/admin\/material-publications\/[^/]+\/retry$/u,
        async (route) => {
          if (route.request().method() !== "POST") {
            await route.fallback();
            return;
          }
          retries.push({
            versionId: route.request().url().split("/").at(-2),
            idempotencyKey: route.request().headers()["idempotency-key"],
          });
          await route.fulfill({
            status: 202,
            json: {
              candidateId: PUBLICATION_ROWS[0].versionId,
              publicationEpoch: 1,
              attempt: 2,
            },
          });
        },
      );
    });

    const failed = page.locator("tbody tr", { hasText: "发布失败讲义" });
    const invalidated = page.locator("tbody tr", { hasText: "发布失效讲义" });
    await expect(failed).toContainText("发布失败，可重试");
    await expect(invalidated).toContainText("发布已失效，需重新送审");
    await expect(page.getByRole("button", { name: "重试发布" })).toHaveCount(1);
    await expect(failed.getByRole("button", { name: "重试发布" })).toBeVisible();
    await expect(invalidated.getByRole("button", { name: "重试发布" })).toHaveCount(0);

    await failed.getByRole("button", { name: "重试发布" }).click();
    await expect(page.getByText("已受理发布重试，稍后刷新查看结果。")).toBeVisible();
    await expect.poll(() => retries.length).toBe(1);
    expect(retries[0].versionId).toBe(PUBLICATION_ROWS[0].versionId);
    expect(retries[0].idempotencyKey).toBeTruthy();
  });
});

test.describe("待审版本", () => {
  test("提取失败的版本先重试提取，之后才能通过", async ({ page }) => {
    await openMaterials(page, "?section=review");
    await expect(page.getByRole("heading", { name: "待审版本" })).toBeVisible();
    const failed = page.locator("tbody tr", { hasText: "提取失败讲义" });
    await failed.getByRole("button", { name: "审核" }).click();
    await expect(page.locator(".material-review-detail .panel-hint")).toContainText(
      "提取失败，暂不能通过审核",
    );
    await expect(page.getByRole("button", { name: "通过" })).toBeDisabled();

    await page.getByRole("button", { name: "重试提取" }).click();
    await expect(page.getByText("已受理提取重试，请稍后刷新。")).toBeVisible();
    await expect(page.getByRole("button", { name: "通过" })).toBeEnabled();
    await expect(page.locator(".material-review-detail")).not.toContainText("暂不能通过审核");
    await page.getByRole("button", { name: "通过" }).click();
    await expect(page.getByText("已通过该版本。")).toBeVisible();
  });

  test("驳回展开后必须填写理由", async ({ page }) => {
    await openMaterials(page, "?section=review");
    const ready = page.locator("tbody tr", { hasText: "待审讲义" });
    await ready.getByRole("button", { name: "审核" }).click();
    await expect(page.getByRole("button", { name: "通过" })).toBeEnabled();
    const preview = page.getByRole("link", { name: "预览待审原件" });
    await expect(preview).toHaveAttribute(
      "href",
      /\/api\/v1\/material-versions\/.+\/preview\?fileId=.+/u,
    );
    await page.getByRole("button", { name: "驳回" }).click();
    await page.getByRole("button", { name: "确认驳回" }).click();
    await expect(page.getByRole("alert").filter({ hasText: "驳回必须填写理由。" })).toBeVisible();
    await page.getByLabel(/驳回理由/).fill("提取文本不完整");
    await page.getByRole("button", { name: "确认驳回" }).click();
    await expect(page.getByText("已驳回该版本。")).toBeVisible();
  });
});

test.describe("撤下", () => {
  test("影响变化后要求重新确认再批准", async ({ page }) => {
    await openMaterials(page, `?section=takedown&material=${MATERIAL_IDS.available}`);
    await expect(page.getByRole("heading", { name: "撤下" })).toBeVisible();
    await page.getByLabel("撤下原因").fill("内容过时");
    await page.getByRole("button", { name: "发起撤下申请" }).click();
    await expect(page.getByText("已提交撤下申请，请确认影响范围。")).toBeVisible();
    await expect(
      page.locator(".detail .detail-row").filter({ hasText: "已上线课程" }),
    ).toContainText("示例课程");
    await expect(page.locator(".detail .detail-row").filter({ hasText: "影响指纹" })).toHaveCount(
      0,
    );

    await page.getByRole("button", { name: "确认影响" }).click();
    await expect(page.getByText("已确认撤下影响。")).toBeVisible();
    await expect(page.getByRole("button", { name: "批准撤下" })).toBeEnabled();
    await page.getByRole("button", { name: "批准撤下" }).click();
    await expect(page.getByText("影响已变化，请重新确认影响后再决定。")).toBeVisible();
    await expect(page.getByText("影响已变化，请重新读取影响并重新确认。")).toBeVisible();
    await expect(page.getByRole("button", { name: "批准撤下" })).toBeDisabled();

    await page.getByRole("button", { name: "确认影响" }).click();
    await expect(page.getByRole("button", { name: "批准撤下" })).toBeEnabled();
    await page.getByRole("button", { name: "批准撤下" }).click();
    await expect(page.getByText("已批准撤下。")).toBeVisible();
  });
});

test.describe("上传与版本", () => {
  test("多文件逐个完成哈希、上传与确认后可送审", async ({ page }) => {
    await openMaterials(page);
    await page.getByRole("button", { name: "新建资料" }).click();
    await expect(page.getByRole("heading", { name: "新建资料" })).toBeVisible();
    await page.getByLabel("资料名称（多文件时附加文件名）").fill("示例讲义");
    await page.getByLabel("版本说明").fill("初版");
    await page.locator('input[type="file"]').setInputFiles([
      { name: "alpha.pdf", mimeType: "application/pdf", buffer: Buffer.from("%PDF-1.4 alpha") },
      { name: "beta.pdf", mimeType: "application/pdf", buffer: Buffer.from("%PDF-1.4 beta") },
    ]);
    await page.getByRole("button", { name: "开始上传" }).click();
    await expect(page.getByText("已确认，可送审")).toHaveCount(2, { timeout: 20_000 });

    await page.getByRole("button", { name: "送审" }).first().click();
    await expect(page.getByText("已送审")).toHaveCount(1);
  });
});

test("资料详情按版本切换原件，无可用版本时禁用撤下", async ({ page }) => {
  await openMaterials(page);
  await page.getByRole("link", { name: "待审讲义" }).click();
  await expect(page.getByRole("button", { name: "撤下", exact: true })).toBeDisabled();
  await page.getByRole("link", { name: "返回资料列表" }).click();
  await page.route("**/materials/*/management", (route) => {
    const version = (versionId, versionNo, fileId) => ({
      versionId,
      versionNo,
      status: versionNo === 1 ? "AVAILABLE" : "PENDING_REVIEW",
      file: {
        fileId,
        fileName: "file.pdf",
        mediaType: "application/pdf",
        sizeBytes: 4096,
        uploadState: "CONFIRMED",
        extractionState: "READY",
      },
    });
    return route.fulfill({
      json: {
        materialId: MATERIAL_IDS.available,
        name: "示例讲义",
        currentAvailableVersionId: MATERIAL_IDS.versionAvailable,
        versions: [
          version(MATERIAL_IDS.versionAvailable, 1, MATERIAL_IDS.fileAvailable),
          version(MATERIAL_IDS.versionPending, 2, MATERIAL_IDS.filePending),
        ],
      },
    });
  });
  await page.getByRole("link", { name: "示例讲义" }).click();
  const selector = page.getByLabel("预览版本");
  await expect(selector).toHaveValue(MATERIAL_IDS.versionPending);
  await expect(page.locator("iframe")).toHaveAttribute("src", new RegExp(MATERIAL_IDS.filePending));
  await selector.selectOption(MATERIAL_IDS.versionAvailable);
  await expect(page.locator("iframe")).toHaveAttribute(
    "src",
    new RegExp(MATERIAL_IDS.fileAvailable),
  );
});

test("PDF 预览拒绝错误文档，重试和打开均按版本重新鉴权", async ({ page }) => {
  await openMaterials(page);
  const grants = [];
  await page.route("**/material-versions/*/preview?*", (route) => {
    const request = route.request();
    if (request.headers().range !== "bytes=0-4")
      return route.fulfill({
        status: 200,
        contentType: "application/pdf",
        body: "%PDF-1.4\n%%EOF",
      });
    grants.push([
      new URL(request.url()).pathname + new URL(request.url()).search,
      request.headers().range,
    ]);
    if (grants.length === 1 || grants.length === 4)
      return route.fulfill({ status: 403, body: "Denied" });
    if (grants.length === 2)
      return route.fulfill({ status: 206, contentType: "application/xml", body: "<err>" });
    return route.fulfill({
      status: 206,
      contentType: "application/pdf",
      body: "%PDF-",
      headers: { "content-length": "5", "content-range": "bytes 0-4/1000" },
    });
  });
  await page.getByRole("link", { name: "示例讲义" }).click();
  for (let attempt = 0; attempt < 2; attempt++) {
    await expect(page.getByRole("alert")).toContainText("无法预览");
    await expect(page.locator("iframe")).toHaveCount(0);
    await page.getByRole("button", { name: "重新加载 PDF" }).click();
  }
  await expect(page.locator("iframe")).toBeVisible();
  const button = page.getByRole("button", { name: "在新窗口打开 PDF" });
  const probes = () => grants.filter(([, range]) => range === "bytes=0-4");
  await expect.poll(() => probes().length).toBe(3);
  await button.click();
  await expect(page.getByRole("alert")).toContainText("无法打开 PDF");
  expect(probes()).toEqual(
    Array(4).fill([
      `/api/v1/material-versions/${MATERIAL_IDS.versionAvailable}/preview?fileId=${MATERIAL_IDS.fileAvailable}`,
      "bytes=0-4",
    ]),
  );
});
