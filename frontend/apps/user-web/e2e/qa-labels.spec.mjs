import { expect, test } from "@playwright/test";
import { createAccountDouble } from "./support/fake-account-api.mjs";
import { createUserActivityDouble } from "./support/fake-activity-api.mjs";

test("我的反馈显示问答对象名称", async ({ page }) => {
  const account = createAccountDouble();
  account.signInAs("student@example.test");
  const activity = createUserActivityDouble({ accountState: account.state });
  await account.attach(page);
  await activity.attach(page);
  const rows = activity.state.feedbackList;
  rows.push({ ...rows[0], feedbackId: "dddddddd-2222-4222-8222-000000000002" });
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
    await page.screenshot({ path: process.env.QA_EVIDENCE_DIR + "/user-list.png", fullPage: true });
  for (const [targetType, label, type, targetLabel] of [
    ["answer", "回答", "answer_error", "二叉树的遍历顺序"],
    ["citation", "引用", "citation_issue", "数据结构讲义 · 第 3 页"],
  ]) {
    const entry = Object.values(activity.state.feedbacks)[0];
    Object.assign(entry, { targetType, type, targetLabel });
    await page.goto("/feedback/" + entry.feedbackId);
    await expect(page.getByText(label, { exact: true }).first()).toBeVisible();
    if (process.env.QA_EVIDENCE_DIR)
      await page.screenshot({
        path: process.env.QA_EVIDENCE_DIR + "/user-" + targetType + ".png",
        fullPage: true,
      });
  }
});
