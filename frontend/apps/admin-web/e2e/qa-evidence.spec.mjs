import { expect, test } from "@playwright/test";
import { mockAdminApi } from "./support/admin-api.mjs";

const ADMIN_ID = "11111111-1111-4111-8111-111111111111";
const FEEDBACK_ID = "dddddddd-dddd-4ddd-8ddd-000000000001";

function detailWithEvidence(evidence, assigneeId = ADMIN_ID) {
  return {
    feedbackId: FEEDBACK_ID,
    type: "answer_error",
    stage: "pending",
    revision: 1,
    targetType: "answer",
    assignee: { id: assigneeId, name: "示例管理员", role: "ADMIN" },
    transferReason: null,
    conclusion: null,
    evidenceSummary: { count: 3, versionId: "eeeeeeee-eeee-4eee-8eee-000000000001" },
    targetVersion: "eeeeeeee-eeee-4eee-8eee-000000000001",
    description: "回答需要核对",
    disputes: [],
    canDispute: false,
    evidence,
  };
}

test("原文和处理版本缺失时保留空态和刷新提示，禁止提交处理", async ({ page }) => {
  const server = await mockAdminApi(page);
  server.signInAs("ADMIN");
  const detail = detailWithEvidence([
    {
      versionId: "33333333-3333-4333-8333-333333333331",
      targetType: "answer",
      targetId: "33333333-3333-4333-8333-333333333332",
      label: "回答",
      fileId: null,
      text: null,
    },
  ]);
  delete detail.revision;
  await page.route(`**/api/v1/feedbacks/${FEEDBACK_ID}`, (route) =>
    route.fulfill({ json: detail }),
  );
  await page.goto("/feedback");
  await page
    .getByRole("row")
    .filter({ has: page.getByRole("cell", { name: "示例课程 A", exact: true }) })
    .getByRole("button", { name: "查看" })
    .click();
  await expect(page.getByRole("region", { name: "问答证据" })).toContainText("暂无原文。");
  await expect(page.getByText("暂时无法处理，请刷新详情后重试。")).toBeVisible();
  await expect(page.getByLabel("分派操作")).toHaveCount(0);
});

test("问答反馈按邮箱搜索时只提供管理员", async ({ page }) => {
  const server = await mockAdminApi(page);
  server.signInAs("ADMIN");
  await page.route(`**/api/v1/feedbacks/${FEEDBACK_ID}`, (route) =>
    route.fulfill({ json: detailWithEvidence([]) }),
  );
  await page.goto("/feedback");
  await page
    .getByRole("row")
    .filter({ has: page.getByRole("cell", { name: "示例课程 A", exact: true }) })
    .getByRole("button", { name: "查看" })
    .click();
  await page.getByLabel("分派操作").selectOption("reassign");
  await expect(page.getByLabel("账号角色")).toHaveCount(0);
  await page.getByLabel("按邮箱或昵称搜索").fill("example.test");
  const choices = page.getByLabel("新处理人");
  await expect(choices).toContainText("admin@example.test");
  await expect(choices).not.toContainText("teacher@example.test");
});

test("admin read-only evidence shares the safe raw renderer and never shows thinking or unauthorized content", async ({
  page,
}) => {
  const server = await mockAdminApi(page);
  server.signInAs("ADMIN");
  const questionId = "22222222-2222-4222-8222-222222222221";
  const answerId = "33333333-3333-4333-8333-333333333331";
  const citationId = "44444444-4444-4444-8444-444444444441";
  await page.route(`**/api/v1/feedbacks/${FEEDBACK_ID}`, (route) => {
    if (route.request().method() !== "GET") return route.fallback();
    return route.fulfill({
      json: detailWithEvidence([
        {
          versionId: questionId,
          targetType: "question",
          targetId: questionId,
          label: "问题",
          fileId: null,
          relatedMaterials: [],
          text: "<script>window.__xss=1</script>\n[坏链接](javascript:alert(1))\n[安全链接](https://example.test/doc)",
        },
        {
          versionId: answerId,
          targetType: "answer",
          targetId: answerId,
          label: "回答",
          fileId: null,
          relatedMaterials: [],
          thinking: "不应显示的模型思考",
          text: "# 标题\n\n| 列 | 值 |\n| --- | --- |\n| 引用 | 3 |\n\n```mermaid\ngraph TD; A-->B\n```\n\n温差为 4.8℃。[cite:1,2]\n\n应在同一高度测温 [cite:1]。\n\n> 示例。[cite:1]\n引文续行 [cite:1]。\n\n- 测点记录\n  列表续行 [cite:1]。\n\n~~~\n代码。[cite:1]\n~~~\n\n未绑定。[cite:9]",
        },
        {
          versionId: "77777777-7777-4777-8777-777777777771",
          targetType: "citation",
          targetId: "44444444-4444-4444-8444-444444444442",
          citationId: "44444444-4444-4444-8444-444444444442",
          answerVersionId: answerId,
          ordinal: 2,
          label: "林下温度",
          fileId: null,
          relatedMaterials: [],
        },
        {
          versionId: "77777777-7777-4777-8777-777777777771",
          targetType: "citation",
          targetId: citationId,
          citationId,
          answerVersionId: answerId,
          ordinal: 1,
          label: "数字信号处理",
          fileId: "88888888-8888-4888-8888-888888888881",
          relatedMaterials: [
            {
              materialId: "66666666-6666-4666-8666-666666666661",
              materialVersionId: "77777777-7777-4777-8777-777777777771",
            },
          ],
        },
      ]),
    });
  });
  await page.goto("/feedback");
  await page
    .getByRole("row")
    .filter({ has: page.getByRole("cell", { name: "示例课程 A", exact: true }) })
    .getByRole("button", { name: "查看" })
    .click();
  const evidence = page.locator(".qa-evidence");
  await expect(evidence).toBeVisible();
  await expect(evidence.getByRole("heading", { name: "标题" })).toBeVisible();
  await expect(evidence.getByRole("table")).toContainText("引用");
  await expect(evidence).toContainText("graph TD; A-->B");
  await expect(evidence).toContainText("数字信号处理");
  await expect(evidence).toContainText("应在同一高度测温。");
  await expect(evidence.locator(".qa-citation-line")).toHaveText(["[1][2]", "[1]"]);
  await expect(evidence.locator("blockquote")).toContainText("示例。[cite:1]");
  await expect(evidence).toContainText("引文续行 [cite:1]。");
  await expect(evidence).toContainText("列表续行 [cite:1]。");
  await expect(evidence).toContainText("代码。[cite:1]");
  await expect(evidence).toContainText("未绑定。[cite:9]");
  await expect(evidence).toContainText("<script>window.__xss=1</script>");
  expect(await page.evaluate(() => window.__xss)).toBeUndefined();
  await expect(evidence.locator('a[href^="javascript:"]')).toHaveCount(0);
  const safe = evidence.getByRole("link", { name: "安全链接" });
  await expect(safe).toHaveAttribute("href", "https://example.test/doc");
  await expect(safe).toHaveAttribute("rel", /noopener/u);
  await expect(page.getByText("不应显示的模型思考")).toHaveCount(0);
});

test("admin without handler evidence projection sees no evidence content", async ({ page }) => {
  const server = await mockAdminApi(page);
  server.signInAs("ADMIN");
  await page.goto("/feedback");
  await page
    .getByRole("row")
    .filter({ has: page.getByRole("cell", { name: "示例课程 A", exact: true }) })
    .getByRole("button", { name: "查看" })
    .click();
  await expect(page.getByRole("heading", { name: "反馈详情", level: 2 })).toBeVisible();
  await expect(page.locator(".qa-evidence")).toHaveCount(0);
  await expect(page.getByText("问答证据")).toHaveCount(0);
});

test("stale handler projection is hidden even if a response carries evidence", async ({ page }) => {
  const server = await mockAdminApi(page);
  server.signInAs("ADMIN");
  await page.route(`**/api/v1/feedbacks/${FEEDBACK_ID}`, (route) => {
    if (route.request().method() !== "GET") return route.fallback();
    return route.fulfill({
      json: detailWithEvidence(
        [
          {
            versionId: "33333333-3333-4333-8333-333333333331",
            targetType: "answer",
            targetId: "33333333-3333-4333-8333-333333333331",
            label: "回答",
            fileId: null,
            relatedMaterials: [],
            text: "另一个处理人的证据正文",
          },
        ],
        "99999999-9999-4999-8999-999999999999",
      ),
    });
  });
  await page.goto("/feedback");
  await page
    .getByRole("row")
    .filter({ has: page.getByRole("cell", { name: "示例课程 A", exact: true }) })
    .getByRole("button", { name: "查看" })
    .click();
  await expect(page.getByRole("heading", { name: "反馈详情", level: 2 })).toBeVisible();
  await expect(page.locator(".qa-evidence")).toHaveCount(0);
  await expect(page.getByText("另一个处理人的证据正文")).toHaveCount(0);
});
