import { expectBackHeading } from "../../../e2e/support/back-heading.mjs";
import { expect, test } from "@playwright/test";
import { mockAdminApi } from "./support/admin-api.mjs";

const FEEDBACK_BASE = "/feedback";

async function openFeedback(page) {
  const server = await mockAdminApi(page);
  server.signInAs("ADMIN");
  await page.goto(FEEDBACK_BASE);
  await expect(page.getByRole("heading", { name: "反馈处理", level: 2 })).toBeVisible();
  const inbox = page.getByRole("table", { name: "反馈处理列表" });
  await expect(inbox.locator("tbody tr")).toHaveCount(20);
  return { server, inbox };
}

function rowWithCell(page, label) {
  return page
    .getByRole("table", { name: "反馈处理列表" })
    .locator("tbody tr")
    .filter({ has: page.getByRole("cell", { name: label, exact: true }) });
}

async function openDetail(page, label) {
  await rowWithCell(page, label).getByRole("button", { name: "查看" }).click();
  await expect(page.getByRole("heading", { name: "反馈详情", level: 2 })).toBeVisible();
}

function facts(page) {
  return page.locator(".detail").first();
}

test("普通反馈排除同名非维护人，资格失效后清空选择并允许接管", async ({ page }) => {
  const { server } = await openFeedback(page);
  const teacher = server.state.accounts.find(
    (entry) => entry.accountId === server.accountIds.teacher,
  );
  server.state.accounts.push({
    ...teacher,
    accountId: "aaaaaaaa-1234-4000-8000-000000000003",
    email: "unrelated@example.test",
  });
  const directory = [];
  page.on("request", (req) => {
    if (new URL(req.url()).pathname.endsWith("/admin/accounts")) directory.push(req.url());
  });
  await openDetail(page, "示例课程 A");
  await page.getByLabel("分派操作").selectOption("reassign");
  const choices = page.getByLabel("新处理人");
  await expect(choices).toContainText(teacher.email);
  await expect(choices).not.toContainText("unrelated@example.test");
  await choices.selectOption(teacher.accountId);
  teacher.accountStatus = "DISABLED";
  await page.route(
    "**/feedbacks/*/assignment",
    (route) =>
      route.fulfill({
        status: 409,
        json: { code: "FEEDBACK_ASSIGNEE_INELIGIBLE", message: "资格失效" },
      }),
    { times: 1 },
  );
  await page.getByLabel("分派原因").fill("移交维护人");
  const submit = page.getByRole("button", { name: "提交分派" });
  await submit.click();
  await expect(page.getByText("暂无合格维护人，管理员可选择接管。")).toBeVisible();
  await expect(submit).toBeDisabled();
  expect(directory).toEqual([]);
  await page.getByLabel("分派操作").selectOption("take_over");
  await submit.click();
  await expect(page.getByText("已更新处理人。")).toBeVisible();
});

test("按邮箱重新分派，提交处理人 UUID", async ({ page }) => {
  const { server } = await openFeedback(page);
  await openDetail(page, "示例课程 A");
  await page.getByLabel("分派操作").selectOption("reassign");
  await page.getByLabel("按邮箱或昵称搜索").fill("teacher@example.test");
  await page.getByLabel("新处理人").selectOption({ label: "示例教师（teacher@example.test）" });
  await page.getByLabel("分派原因").fill("ADMIN_QUEUE");
  const assigned = page.waitForRequest("**/feedbacks/*/assignment");
  await page.getByRole("button", { name: "提交分派" }).click();
  expect((await assigned).postDataJSON().assigneeId).toBe(server.accountIds.teacher);
  await expect(page.getByText("已更新处理人。")).toBeVisible();
  await expect(facts(page)).toContainText("ADMIN_QUEUE");
  await page.getByRole("link", { name: "返回反馈列表" }).click();
  await expect(rowWithCell(page, "示例课程 A")).toContainText("ADMIN_QUEUE");
});

test.describe("反馈列表与详情", () => {
  test("列表分页、筛选后回到第 1 页并可清除", async ({ page }) => {
    const { inbox } = await openFeedback(page);
    const navigation = page.getByRole("navigation", { name: "管理功能" });
    await expect(navigation.getByRole("link", { name: "反馈处理" })).toHaveAttribute(
      "aria-current",
      "page",
    );
    await expect(page.getByText(/共 23 条/)).toBeVisible();

    await page.getByRole("button", { name: "下一页" }).click();
    await expect(inbox.locator("tbody tr")).toHaveCount(3);
    await expect(page.getByText(/第 2 \/ 2 页/)).toBeVisible();

    await page.getByLabel("阶段").selectOption("in_progress");
    await page.getByRole("button", { name: "查询" }).click();
    await expect(page.getByText(/共 2 条/)).toBeVisible();
    await expect(page.getByLabel("兜底范围")).toHaveCount(0);
    await inbox.getByRole("button", { name: "查看" }).first().click();
    await expect(inbox).toHaveCount(0);
    await page.reload();
    await page.getByRole("link", { name: "返回反馈列表" }).click();
    await expect(page.getByLabel("阶段")).toHaveValue("in_progress");
    await page.getByRole("button", { name: "清除" }).click();
    await expect(page.getByText(/共 23 条/)).toBeVisible();
  });

  test("详情展示目标、证据摘要、处理历史与当前处理人", async ({ page }) => {
    await openFeedback(page);
    await openDetail(page, "示例课程 A");
    await expectBackHeading(page, "返回反馈列表", "反馈详情");
    const detail = facts(page);
    await expect(detail).toContainText("示例课程 A");
    await expect(detail).toContainText("课程信息");
    await expect(detail).toContainText("待处理");
    await expect(detail).toContainText("未分派");
    await expect(detail).toContainText("2 条");
    await expect(detail).toContainText("课程简介与实际情况不一致");
    await expect(page.getByText("暂无处理记录。")).toBeVisible();
  });

  test("接手后须先受理才能记录结论，列表与详情同步更新", async ({ page }) => {
    await openFeedback(page);
    await openDetail(page, "示例课程 A");
    const conclude = page.getByRole("button", { name: "提交结论" });
    await expect(conclude).toHaveCount(0);

    await page.getByLabel("分派操作").selectOption("take_over");
    await page.getByRole("button", { name: "提交分派" }).click();
    await expect(page.getByText("请填写分派原因。")).toBeVisible();

    await page.getByLabel("分派原因").fill("PDF_RENDER");
    await page.getByRole("button", { name: "提交分派" }).click();
    await expect(page.getByText("已更新处理人。")).toBeVisible();
    await expect(facts(page)).toContainText("示例管理员（管理员）");
    await expect(facts(page)).toContainText("PDF_RENDER");
    await expect(facts(page)).toContainText("待处理");
    await expect(conclude).toHaveCount(0);
    await page.getByRole("button", { name: "受理反馈" }).click();
    await expect(facts(page)).toContainText("处理中");
    await expect(conclude).toBeVisible();
    await page.getByRole("link", { name: "返回反馈列表" }).click();
    await expect(rowWithCell(page, "示例课程 A")).toContainText("处理中");
    await expect(rowWithCell(page, "示例课程 A")).toContainText("PDF_RENDER");
  });

  test("记录结论后进入已回复并刷新列表", async ({ page }) => {
    await openFeedback(page);
    await openDetail(page, "示例资料：讲义.pdf");
    await expect(page.getByRole("button", { name: "提交结论" })).toHaveCount(0);
    await page.getByLabel("分派操作").selectOption("take_over");
    await page.getByLabel("分派原因").fill("核对讲义页码");
    await page.getByRole("button", { name: "提交分派" }).click();
    await page.getByLabel("结论结果").fill("已核对并修正引用");
    await page.getByLabel("结论依据").fill("依据正文与资料第 3 页");
    await page.getByLabel("需要修订").check();
    await page.getByRole("button", { name: "提交结论" }).click();
    await expect(page.getByText("已记录结论。")).toBeVisible();
    await expect(page.locator(".detail").filter({ hasText: "结论结果" })).toContainText(
      "已核对并修正引用",
    );
    await expect(facts(page)).toContainText("已回复");
    await expect(page.getByRole("button", { name: "提交结论" })).toHaveCount(0);
    await expect(page.getByText("该反馈已回复，提交人提出异议后可再次处理。")).toBeVisible();
    await page.getByRole("link", { name: "返回反馈列表" }).click();
    await expect(page.getByText(/共 22 条/)).toBeVisible();
  });

  test("查看异议并给出重新处理入口", async ({ page }) => {
    await openFeedback(page);
    await openDetail(page, "示例课程 A · 第 2 章 · 第 1 节");
    await expect(facts(page)).toContainText("需要课程负责人复核");
    await page.getByRole("button", { name: "查看异议（1）" }).click();
    await expect(page.getByText("证据与正文不一致")).toBeVisible();
    await expect(
      page.getByText("异议已重新开启处理，可以重新记录结论或调整处理人。"),
    ).toBeVisible();

    await page.getByRole("link", { name: "返回反馈列表" }).click();
    await openDetail(page, "示例课程 A");
    await page.getByRole("button", { name: "查看异议（0）" }).click();
    await expect(page.getByText("该反馈暂无异议。")).toBeVisible();
  });
});

test("普通待办同时展示兜底原因和待转派标记", async ({ page }) => {
  const server = await mockAdminApi(page);
  server.signInAs("ADMIN");
  const item = server.state.feedback[0];
  item.transferReason = "NO_ELIGIBLE_MAINTAINER";
  const [, , disputed, queued, assigned, future] = server.state.feedback;
  disputed.transferReason = "DISPUTE_ESCALATED";
  queued.transferReason = "ADMIN_QUEUE";
  assigned.assignee = { id: server.accountIds.teacher, name: "示例教师", role: "teacher" };
  assigned.transferReason = "请复查 PDF_RENDER 的图例。";
  future.transferReason = "UNKNOWN_ROUTING_REASON";
  item.updatedAt = "2026-12-05T02:00:00Z";
  await page.goto(FEEDBACK_BASE);
  await expect(page.getByLabel("阶段")).toBeVisible();
  await expect(rowWithCell(page, item.targetLabel)).toContainText("暂无合格维护人");
  await expect(rowWithCell(page, "示例课程 A · 第 2 章 · 第 1 节")).toContainText("待转派");
  await expect(rowWithCell(page, disputed.targetLabel)).toContainText(
    "提交人提出异议，已转交管理员复核",
  );
  await expect(rowWithCell(page, queued.targetLabel)).toContainText("等待管理员处理");
  await expect(rowWithCell(page, assigned.targetLabel)).toContainText(assigned.transferReason);
  await expect(rowWithCell(page, future.targetLabel)).toContainText("等待分派");
  await expect(page.locator("tbody")).not.toContainText(
    /ADMIN_QUEUE|DISPUTE_ESCALATED|NO_ELIGIBLE_MAINTAINER|UNKNOWN_ROUTING_REASON/,
  );
  await openDetail(page, item.targetLabel);
  await expect(facts(page)).toContainText("暂无合格维护人，已转交管理员处理");
  await expect(facts(page)).not.toContainText(item.transferReason);
});
test("仅当前处理人可见只读问答证据，改派后隐藏", async ({ page }) => {
  const { server } = await openFeedback(page);
  const feedbackId = server.feedbackIds.assigned;
  let handler = { id: server.accountIds.admin, role: "ADMIN", name: "示例管理员" };
  await page.route(`**/feedbacks/${feedbackId}`, (route) =>
    route.fulfill({
      json: {
        ...server.state.feedback.find((row) => row.feedbackId === feedbackId),
        stage: "in_progress",
        type: "citation_issue",
        targetType: "citation",
        description: "第 2 页不是原文出处",
        assignee: handler,
        evidenceSummary: { count: 3 },
        evidence: [
          {
            targetType: "question",
            label: "问题",
            versionId: "q1",
            targetId: "q1",
            text: "弹性碰撞的条件是什么？",
          },
          {
            targetType: "answer",
            label: "回答",
            versionId: "a1",
            targetId: "a1",
            text: "动量和动能均守恒。\n[cite:1]",
          },
          {
            targetType: "citation",
            targetId: "c1",
            versionId: "m1",
            label: "力学讲义",
            locators: [{ unitRef: "第 2 页", start: 0, end: 18 }],
          },
        ],
      },
    }),
  );
  await openDetail(page, "示例课程 A");
  await expect(page.getByText("动量和动能均守恒。", { exact: false })).toBeVisible();
  await expect(page.getByRole("button", { name: "提交结论" })).toBeVisible();
  await expect(page.getByRole("heading", { name: "问答证据" })).toBeVisible();
  if (process.env.QUOTA_SCREEN_DIR)
    await page.screenshot({ path: `${process.env.QUOTA_SCREEN_DIR}/evidence.png`, fullPage: true });
  handler = { id: "cccccccc-cccc-4ccc-8ccc-000000000099", role: "ADMIN", name: "另一位管理员" };
  await page.reload();
  await expect(facts(page)).toContainText("3 条");
  await expect(facts(page)).toContainText("另一位管理员");
  await expect(page.getByText("问答证据")).toHaveCount(0);
  await expect(page.getByText(/弹性碰撞/)).toHaveCount(0);
  await expect(page.getByRole("button", { name: "提交结论" })).toHaveCount(0);
  if (process.env.QUOTA_SCREEN_DIR)
    await page.screenshot({
      path: `${process.env.QUOTA_SCREEN_DIR}/reassigned.png`,
      fullPage: true,
    });
});
