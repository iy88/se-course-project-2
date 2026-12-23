import { expect, test } from "@playwright/test";
import { createAccountDouble } from "./support/fake-account-api.mjs";
import { createUserActivityDouble } from "./support/fake-activity-api.mjs";

async function setup(page) {
  const account = createAccountDouble();
  account.signInAs("student@example.test");
  const activity = createUserActivityDouble({ accountState: account.state });
  await account.attach(page);
  await activity.attach(page);
  await page.route("**/api/v1/public/course-categories", (route) =>
    route.fulfill({ json: { items: [] } }),
  );
  return Object.values(activity.state.feedbacks)[0];
}

const course = "城市热岛调查：从校园出发";
const section = "从六次配对读数画出温差曲线";
const question =
  "请对照课程资料和我的两份附件，引用 PDF 讲义说明同步测温的方法，再引用 PNG 折线图《六个时刻的气温变化》比较广场与林下14时的读数。简答。";
const sessionId = "dddddddd-2222-4222-8222-000000000003";
const citations = [
  {
    titleSnapshot: "同一时刻，哪里更热？",
    fileNameSnapshot: "guide.pdf",
    courseTitleSnapshot: course,
    ordinal: 1,
    locators: [{ unitRef: "p=1", start: 0, end: 239 }],
  },
  {
    titleSnapshot: "六个时刻的气温变化",
    fileNameSnapshot: "curve.png",
    courseTitleSnapshot: course,
    ordinal: 3,
    locators: [{ unitRef: "file=curve.png" }],
  },
];
const qaContext = {
  question,
  sessionId,
  answerVersion: 2,
  courseTitle: course,
  sectionTitle: section,
  materialTitle: null,
  citations,
};

test("处理信息和资料修订显示中文原因及审核结果", async ({ page }) => {
  const entry = await setup(page);
  entry.assignee = null;
  entry.stage = "in_progress";
  entry.transferReason = "DISPUTE_ESCALATED";
  entry.materialRevisions = [
    {
      materialId: entry.targetVersion,
      currentAvailableVersion: null,
      candidateVersion: null,
      auditOutcome: "REJECTED",
      visibleReasonSummary: "缺少温度记录。",
    },
  ];
  await page.goto("/feedback/" + entry.feedbackId);
  await page.getByText("处理信息与编号").click();
  await expect(page.getByText("提交人提出异议，已转交管理员复核")).toBeVisible();
  await expect(page.getByRole("cell", { name: "已驳回" })).toBeVisible();
  await expect(page.locator("body")).not.toContainText(/DISPUTE_ESCALATED|REJECTED/);
});

test("已有处理人时保留与系统码同名的分派说明", async ({ page }) => {
  const entry = await setup(page);
  entry.transferReason = "ADMIN_QUEUE";
  await page.goto("/feedback/" + entry.feedbackId);
  await page.getByText("处理信息与编号").click();
  await expect(page.getByText("ADMIN_QUEUE", { exact: true })).toBeVisible();
  await expect(page.locator(".feedback-metadata")).not.toContainText("等待管理员处理");
});

for (const width of [1256, 390]) {
  test("反馈回复、问答来源和引用在 " + width + "px 可读", async ({ page }) => {
    await page.setViewportSize({ width, height: 844 });
    const entry = await setup(page);
    Object.assign(entry, {
      type: "answer_error",
      targetType: "answer",
      targetLabel: "问答回答",
      qaContext,
      evidenceSummary: { count: 4, versionId: entry.targetVersion },
      description: "希望进一步说明配对观测中的测量条件，例如温度计距离地面的高度。",
      conclusion: {
        ...entry.conclusion,
        result: "请将温度计统一放在距地面 1.5 米处，再比较 14 时的配对读数。",
        basis: "核对了《同一时刻，哪里更热？》与《六个时刻的气温变化》两处引用。",
        needRevision: false,
      },
    });
    await page.goto("/feedback/" + entry.feedbackId);
    const reply = page.getByRole("region", { name: "处理回复" });
    await expect(reply.getByText(entry.conclusion.result)).toBeInViewport();
    await expect(reply).toContainText(entry.conclusion.basis);
    await expect(reply.getByText("修订结论")).toBeVisible();
    await expect(reply.getByText("无需修订")).toHaveAttribute("data-required", "false");
    await expect(page.getByText(question)).toBeVisible();
    await expect(page.getByText(course + " / " + section)).toBeVisible();
    await expect(page.getByText("第 2 版回答")).toBeVisible();
    await expect(page.getByRole("link", { name: "查看原会话" })).toHaveAttribute(
      "href",
      "/qa/" + sessionId,
    );
    const sources = page.locator(".feedback-sources li");
    await expect(sources).toHaveCount(2);
    await expect(sources.nth(0)).toContainText("guide.pdf · 第 1 页");
    await expect(sources.nth(1)).toContainText("[3]");
    await expect(page.getByText(entry.targetVersion)).not.toBeVisible();
    expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(
      width,
    );
    if (process.env.QA_EVIDENCE_DIR)
      await page.screenshot({
        path: process.env.QA_EVIDENCE_DIR + "/feedback-" + width + ".png",
        fullPage: true,
      });
    await page.getByText("处理信息与编号").click();
    await expect(page.getByText(entry.targetVersion)).toBeVisible();
    await page.getByLabel(/异议说明/).fill("需要补充说明");
    await page.getByRole("button", { name: "提交异议" }).click();
    await expect(page.getByText("上次回复")).toBeVisible();
    await expect(reply).toHaveCount(0);
    await expect(page.getByText(entry.conclusion.result)).toBeVisible();
  });
}

test("引用问题只显示反馈绑定的引用，删除会话后仍能查看反馈", async ({ page }) => {
  const entry = await setup(page);
  Object.assign(entry, {
    type: "citation_issue",
    targetType: "citation",
    targetLabel: "问答引用",
    stage: "pending",
    conclusion: null,
    canDispute: false,
    qaContext: { ...qaContext, citations: [citations[1]] },
  });
  await page.goto("/feedback/" + entry.feedbackId);
  await expect(page.getByText("反馈的引用")).toBeVisible();
  await expect(page.getByText("[3]")).toBeVisible();
  await expect(page.getByText(/guide.pdf/)).toHaveCount(0);
  await expect(page.getByText("处理回复")).toHaveCount(0);
  entry.qaContext = null;
  await page.reload();
  await expect(page.getByText("原问答或引用信息暂不可用。")).toBeVisible();
  await expect(page.getByText(entry.description)).toBeVisible();
  await expect(page.getByText("查看原会话")).toHaveCount(0);
});

test("课程、章、节和资料反馈按来源层级展示名称", async ({ page }) => {
  const entry = await setup(page);
  for (const [targetType, targetLabel, coursePath] of [
    ["course", course, []],
    ["chapter", "观测方法", [course]],
    ["section", section, [course, "观测方法"]],
    ["material", "测温讲义", [course, "观测方法", section]],
  ]) {
    Object.assign(entry, { targetType, targetLabel, coursePath });
    await page.goto("/feedback/" + entry.feedbackId);
    await expect(page.getByText(targetLabel, { exact: true })).toBeVisible();
    await expect(page.getByText("需要修订")).toHaveAttribute("data-required", "true");
    if (coursePath.length) await expect(page.getByText(coursePath.join(" / "))).toBeVisible();
  }
});
