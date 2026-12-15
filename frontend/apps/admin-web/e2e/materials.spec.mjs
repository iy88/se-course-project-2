import { expect, test } from "@playwright/test";
import { mockAdminApi } from "./support/admin-api.mjs";
import { MATERIAL_IDS, mockMaterialApi } from "./support/material-api.mjs";

async function openMaterials(page, query = "") {
  const server = await mockAdminApi(page);
  server.signInAs("ADMIN");
  await mockMaterialApi(page);
  await page.route("https://storage.example.test/**", (route) =>
    route.fulfill({ status: 200, body: "" }),
  );
  await page.goto(`/materials${query}`);
}

test.describe("资料工作台", () => {
  test("列表展示资料并把筛选写进地址", async ({ page }) => {
    await openMaterials(page);
    await expect(page.getByRole("heading", { name: "资料", level: 2 })).toBeVisible();
    await expect(page.locator("tbody tr")).toHaveCount(2);
    await expect(page.locator("tbody tr").first()).toContainText("示例讲义");
    await expect(page.locator("tbody tr").first()).toContainText("第 1 版");
    await expect(page.getByRole("columnheader", { name: "当前可用版本" })).toBeVisible();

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

  test("维护入口打开资料维护并显示版本文件", async ({ page }) => {
    await openMaterials(page);
    await page.getByRole("button", { name: "维护" }).first().click();
    await expect(page.getByRole("heading", { name: "资料维护" })).toBeVisible();
    await expect(page.locator(".material-manage")).toContainText("示例讲义.pdf");
    await expect(page.getByRole("button", { name: "变更维护人" })).toBeVisible();
    await expect(page.getByRole("button", { name: "预览" })).toBeVisible();
  });
});

test.describe("待审版本", () => {
  test("提取失败的版本先重试提取，之后才能通过", async ({ page }) => {
    await openMaterials(page, "?section=review");
    await expect(page.getByRole("heading", { name: "待审版本" })).toBeVisible();
    const failed = page.locator("tbody tr", { hasText: "提取失败讲义" });
    await failed.getByRole("button", { name: "审核" }).click();
    await expect(page.locator(".material-review-detail .panel-hint")).toContainText("提取失败");
    await expect(page.getByRole("button", { name: "通过" })).toBeDisabled();

    await page.getByRole("button", { name: "重试提取" }).click();
    await expect(page.getByText("已受理提取重试，请稍后刷新。")).toBeVisible();
    await expect(page.getByRole("button", { name: "通过" })).toBeEnabled();
    await page.getByRole("button", { name: "通过" }).click();
    await expect(page.getByText("已通过该版本。")).toBeVisible();
  });

  test("驳回展开后必须填写理由", async ({ page }) => {
    await openMaterials(page, "?section=review");
    const ready = page.locator("tbody tr", { hasText: "待审讲义" });
    await ready.getByRole("button", { name: "审核" }).click();
    await expect(page.getByRole("button", { name: "通过" })).toBeEnabled();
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
    await openMaterials(page, "?section=upload");
    await expect(page.getByRole("heading", { name: "上传与版本" })).toBeVisible();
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

  test("选文件后改名按新名称提交", async ({ page }) => {
    await openMaterials(page, "?section=upload");
    await page.getByLabel("资料名称（多文件时附加文件名）").fill("旧名称");
    await page.getByLabel("版本说明").fill("初版");
    await page
      .locator('input[type="file"]')
      .setInputFiles([
        { name: "alpha.pdf", mimeType: "application/pdf", buffer: Buffer.from("%PDF-1.4 alpha") },
      ]);
    await page.getByLabel("资料名称（多文件时附加文件名）").fill("新名称");
    const created = [];
    page.on("request", (request) => {
      if (
        request.method() === "POST" &&
        new URL(request.url()).pathname.endsWith("/api/v1/materials") &&
        request.postData() !== null
      ) {
        created.push(JSON.parse(request.postData()));
      }
    });
    await page.getByRole("button", { name: "开始上传" }).click();
    await expect(page.getByText("已确认，可送审")).toHaveCount(1, { timeout: 20_000 });
    expect(created).toHaveLength(1);
    expect(created[0].name).toBe("新名称 alpha");
  });

  test("多选后切换到新版本不会提交版本请求", async ({ page }) => {
    await openMaterials(page, "?section=upload");
    await page.getByLabel("版本说明").fill("初版");
    let versionRequests = 0;
    page.on("request", (request) => {
      if (
        request.method() === "POST" &&
        /\/api\/v1\/materials\/[^/]+\/versions$/u.test(new URL(request.url()).pathname)
      ) {
        versionRequests += 1;
      }
    });
    await page.locator('input[type="file"]').setInputFiles([
      { name: "alpha.pdf", mimeType: "application/pdf", buffer: Buffer.from("%PDF-1.4 alpha") },
      { name: "beta.pdf", mimeType: "application/pdf", buffer: Buffer.from("%PDF-1.4 beta") },
    ]);
    await expect(page.getByText("等待上传")).toHaveCount(2);
    await page.getByLabel("为已有资料上传新版本").check();
    await expect(page.getByText("已切换上传模式，请重新选择文件。")).toBeVisible();
    await expect(page.getByText("等待上传")).toHaveCount(0);
    await page.getByRole("button", { name: "开始上传" }).click();
    await page.waitForTimeout(300);
    expect(versionRequests).toBe(0);
  });

  test("混合上传失败后只重试失败项", async ({ page }) => {
    await openMaterials(page, "?section=upload");
    let putFailures = 0;
    await page.route("https://storage.example.test/put/**", (route) => {
      if (putFailures === 0) {
        putFailures += 1;
        return route.fulfill({ status: 403, body: "upload failed" });
      }
      return route.fulfill({ status: 200, body: "" });
    });
    await page.getByLabel("资料名称（多文件时附加文件名）").fill("示例讲义");
    await page.getByLabel("版本说明").fill("初版");
    await page.locator('input[type="file"]').setInputFiles([
      { name: "alpha.pdf", mimeType: "application/pdf", buffer: Buffer.from("%PDF-1.4 alpha") },
      { name: "beta.pdf", mimeType: "application/pdf", buffer: Buffer.from("%PDF-1.4 beta") },
    ]);
    await page.getByRole("button", { name: "开始上传" }).click();
    await expect(page.getByText("上传未完成")).toHaveCount(1, { timeout: 20_000 });
    await expect(page.getByText("已确认，可送审")).toHaveCount(1);

    await page.getByRole("button", { name: "重试此项" }).click();
    await expect(page.getByText("已确认，可送审")).toHaveCount(2, { timeout: 20_000 });
    await expect(page.getByText("上传未完成")).toHaveCount(0);
  });
});
