import { expect, test } from "@playwright/test";
import { mockAdminApi } from "./support/admin-api.mjs";
import { signIn } from "./support/flow.mjs";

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

    await page.getByLabel("兜底范围").selectOption("true");
    await page.getByRole("button", { name: "查询" }).click();
    await expect(page.getByText(/第 1 \/ 1 页，共 4 条/)).toBeVisible();

    await page.getByRole("button", { name: "清除" }).click();
    await expect(page.getByText(/共 23 条/)).toBeVisible();
    await expect(page.getByLabel("兜底范围")).toHaveValue("");

    await page.getByLabel("阶段").selectOption("in_progress");
    await page.getByRole("button", { name: "查询" }).click();
    await expect(page.getByText(/共 2 条/)).toBeVisible();
  });

  test("详情展示目标、证据摘要、处理历史与当前处理人", async ({ page }) => {
    await openFeedback(page);
    await openDetail(page, "示例课程 A");
    const detail = facts(page);
    await expect(detail).toContainText("示例课程 A");
    await expect(detail).toContainText("课程信息");
    await expect(detail).toContainText("待处理");
    await expect(detail).toContainText("未分派");
    await expect(detail).toContainText("2 条");
    await expect(detail).toContainText("课程简介与实际情况不一致");
    await expect(page.getByText("暂无处理记录。")).toBeVisible();
  });

  test("分派处理人后刷新列表与详情", async ({ page }) => {
    await openFeedback(page);
    await openDetail(page, "示例课程 A");

    await page.getByLabel("分派操作").selectOption("take_over");
    await page.getByRole("button", { name: "提交分派" }).click();
    await expect(page.getByText("请填写分派原因。")).toBeVisible();

    await page.getByLabel("分派原因").fill("由管理员处理");
    await page.getByRole("button", { name: "提交分派" }).click();
    await expect(page.getByText("已更新处理人。")).toBeVisible();
    await expect(facts(page)).toContainText("示例管理员（管理员）");
    await expect(facts(page)).toContainText("处理中");
    await expect(rowWithCell(page, "示例课程 A")).toContainText("处理中");
  });

  test("请求转派留下待处理申请", async ({ page }) => {
    await openFeedback(page);
    await openDetail(page, "示例资料：讲义.pdf");
    await page.getByLabel("分派操作").selectOption("request_transfer");
    await page.getByLabel("分派原因").fill("需要课程负责人复核资料");
    await page.getByRole("button", { name: "提交分派" }).click();
    await expect(page.getByText("已更新处理人。")).toBeVisible();
    await expect(facts(page)).toContainText("需要课程负责人复核资料");
    await expect(rowWithCell(page, "示例资料：讲义.pdf")).toContainText("待转派");
  });

  test("记录结论后进入已回复并刷新列表", async ({ page }) => {
    await openFeedback(page);
    await openDetail(page, "示例资料：讲义.pdf");
    await page.getByLabel("结论结果").fill("已核对并修正引用");
    await page.getByLabel("结论依据").fill("依据正文与资料第 3 页");
    await page.getByLabel("需要修订").check();
    await page.getByRole("button", { name: "提交结论" }).click();
    await expect(page.getByText("已记录结论。")).toBeVisible();
    await expect(page.locator(".detail").filter({ hasText: "结论结果" })).toContainText(
      "已核对并修正引用",
    );
    await expect(facts(page)).toContainText("已回复");
    await expect(page.getByText("该反馈已回复，提交人提出异议后可再次处理。")).toBeVisible();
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

    await openDetail(page, "示例课程 A");
    await page.getByRole("button", { name: "查看异议（0）" }).click();
    await expect(page.getByText("该反馈暂无异议。")).toBeVisible();
  });

  test("结论与最新修订不一致时提示刷新", async ({ page }) => {
    const { server } = await openFeedback(page);
    await openDetail(page, "示例课程 A");
    server.bumpFeedbackRevision(server.feedbackIds.assigned);
    await page.getByLabel("结论结果").fill("核对完成");
    await page.getByLabel("结论依据").fill("依据正文记录");
    await page.getByRole("button", { name: "提交结论" }).click();
    await expect(page.getByText("内容已更新，请刷新后重试。")).toBeVisible();

    await page.getByRole("button", { name: "刷新详情" }).click();
    await page.getByLabel("结论结果").fill("核对完成");
    await page.getByLabel("结论依据").fill("依据正文记录");
    await page.getByRole("button", { name: "提交结论" }).click();
    await expect(page.getByText("已记录结论。")).toBeVisible();
  });
});

test.describe("反馈错误与权限", () => {
  test("详情不可见时提示目标不存在", async ({ page }) => {
    const { server } = await openFeedback(page);
    server.removeFeedback(server.feedbackIds.assigned);
    await openDetail(page, "示例课程 A");
    await expect(page.getByText("目标不存在或你没有查看权限。")).toBeVisible();
  });

  test("列表依赖不可用时提示稍后重试", async ({ page }) => {
    const server = await mockAdminApi(page);
    server.signInAs("ADMIN");
    server.failOnce("admin", {
      status: 503,
      code: "DEPENDENCY_UNAVAILABLE",
      message: "反馈服务暂不可用。",
    });
    await page.goto(FEEDBACK_BASE);
    await expect(page.getByText("服务暂不可用，请稍后重试。")).toBeVisible();
  });

  test("空列表显示空态", async ({ page }) => {
    const { server } = await openFeedback(page);
    server.state.feedback = [];
    await page.getByRole("button", { name: "查询" }).click();
    await expect(page.getByText("没有符合条件的反馈。")).toBeVisible();
  });

  test("非管理员不能打开反馈处理", async ({ page }) => {
    const server = await mockAdminApi(page);
    server.signInAs("STUDENT");
    await page.goto(FEEDBACK_BASE);
    await expect(page.getByRole("heading", { name: "当前账号无法进入管理端" })).toBeVisible();
  });

  test("登录后回到请求的反馈处理入口", async ({ page }) => {
    await mockAdminApi(page);
    await page.goto(FEEDBACK_BASE);
    await expect(page.getByRole("heading", { name: "管理员登录" })).toBeVisible();
    await signIn(page, { navigate: false });
    await expect(page.getByRole("heading", { name: "反馈处理", level: 2 })).toBeVisible();
    await expect(page).toHaveURL(/\/feedback$/);
  });
});
