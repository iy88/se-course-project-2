import { expect, test } from "@playwright/test";
import { mockAdminApi } from "./support/admin-api.mjs";

test("问答模型用途与反馈对象显示中文名称", async ({ page }) => {
  const server = await mockAdminApi(page);
  server.signInAs("ADMIN");
  const purposes = ["QA_PLAN", "QA_QUERY", "QA_RERANK", "QA_GENERATION", "QA_TITLE"];
  for (const [i, call] of server.state.modelCalls.entries()) {
    call.purpose = purposes[i % purposes.length];
    call.operation = ["GENERATION", "EMBEDDING", "RERANK", "GENERATION", "GENERATION"][
      i % purposes.length
    ];
    call.model = ["通用模型", "向量模型", "重排模型", "通用模型", "通用模型"][i % purposes.length];
  }
  await page.goto("/statistics/model-usage");
  const calls = page.getByRole("table", { name: "模型调用明细" });
  for (const label of ["检索规划", "问答检索", "证据重排", "回答生成", "会话标题"])
    await expect(calls).toContainText(label);
  if (process.env.QA_EVIDENCE_DIR)
    await page.screenshot({ path: process.env.QA_EVIDENCE_DIR + "/usage.png", fullPage: true });
  await page.getByLabel("用途").selectOption("QA_TITLE");
  await page.getByRole("button", { name: "查询" }).click();
  const titleCalls = server.state.modelCalls.filter((call) => call.purpose === "QA_TITLE");
  await expect(calls.locator("tbody tr")).toHaveCount(titleCalls.length);
  await expect(calls.getByRole("cell", { name: "会话标题", exact: true })).toHaveCount(
    titleCalls.length,
  );
  if (process.env.QA_EVIDENCE_DIR)
    await page.screenshot({
      path: process.env.QA_EVIDENCE_DIR + "/usage-title.png",
      fullPage: true,
    });
  const rows = server.state.feedback;
  Object.assign(rows[0], {
    targetType: "answer",
    type: "answer_error",
    targetLabel: "二叉树的遍历顺序",
  });
  Object.assign(rows[1], {
    targetType: "citation",
    type: "citation_issue",
    targetLabel: "数据结构讲义 · 第 3 页",
  });
  await page.goto("/feedback");
  for (const text of ["回答错误", "引用问题"])
    await expect(page.getByText(text, { exact: false }).first()).toBeVisible();
  if (process.env.QA_EVIDENCE_DIR)
    await page.screenshot({
      path: process.env.QA_EVIDENCE_DIR + "/admin-list.png",
      fullPage: true,
    });
  for (const [targetType, label, type, targetLabel] of [
    ["answer", "回答", "answer_error", "二叉树的遍历顺序"],
    ["citation", "引用", "citation_issue", "数据结构讲义 · 第 3 页"],
  ]) {
    const entry = rows[targetType === "answer" ? 0 : 1];
    Object.assign(entry, { targetType, type, targetLabel });
    await page.goto("/feedback");
    await page
      .getByRole("row")
      .filter({ hasText: targetLabel })
      .getByRole("button", { name: "查看" })
      .click();
    await expect(page.getByText(label, { exact: true }).first()).toBeVisible();
    if (process.env.QA_EVIDENCE_DIR)
      await page.screenshot({
        path: process.env.QA_EVIDENCE_DIR + "/admin-" + targetType + ".png",
        fullPage: true,
      });
  }
});
