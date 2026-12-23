import { test, expect } from "@playwright/test";
import { createAccountDouble } from "./support/fake-account-api.mjs";

const id = "670c0563-05fc-46ad-815b-4b94864f4198";
const label = "城市热环境 · 林下温度测量";
const teacher = { id: "00000000-0000-4000-8000-000000000002", name: "示例教师", role: "teacher" };

async function setup(page, email = "teacher@example.test", own = false) {
  const account = createAccountDouble();
  account.signInAs(email);
  await account.attach(page);
  const state = { reads: 0, writes: [], conflict: false };
  const detail = {
    feedbackId: id,
    type: "section_content",
    targetType: "section",
    stage: "pending",
    revision: 1,
    assignee: teacher,
    transferReason: null,
    conclusion: null,
    pendingTransferRequest: null,
    evidenceSummary: { count: 1, versionId: id },
    targetVersion: id,
    description: "请核对第三段的温度单位，图表用了摄氏度，正文却标成了华氏度。",
    disputes: [],
    canDispute: false,
    evidence: [
      {
        versionId: id,
        targetType: "section",
        targetId: id,
        label,
        relatedMaterials: [],
        fileId: null,
      },
    ],
  };
  if (own) {
    delete detail.evidence;
    Object.assign(detail, {
      materialRevisions: [],
      targetLabel: label,
      coursePath: [],
      relatedMaterialTitles: [],
      qaContext: null,
    });
    await page.route(/\/api\/v1\/feedbacks\?.*/u, (route) =>
      route.fulfill({
        json: {
          items: [{ ...detail, updatedAt: "2026-12-01T09:00:00Z" }],
          total: 1,
          page: 1,
          size: 20,
        },
      }),
    );
  }
  await page.route("**/api/v1/feedback-inbox**", (route) => {
    state.reads++;
    const query = new URL(route.request().url()).searchParams;
    const stage = query.get("stage");
    const visible = detail.stage !== "replied" && (!stage || stage === detail.stage);
    const items = visible
      ? [{ ...detail, hasAssignee: true, targetLabel: label, updatedAt: "2026-12-01T09:00:00Z" }]
      : [];
    return route.fulfill({ json: { items, total: items.length, page: 1, size: 20 } });
  });
  await page.route("**/api/v1/feedbacks/" + id + "**", (route) => {
    const req = route.request();
    if (req.method() === "GET") return route.fulfill({ json: detail });
    const url = new URL(req.url());
    const action = url.pathname.split("/").pop();
    const body = req.postDataJSON() ?? {};
    state.writes.push({ action, body, revision: url.searchParams.get("expectedRevision") });
    detail.revision++;
    if (state.conflict) {
      state.conflict = false;
      return route.fulfill({ status: 409, json: { code: "FB-4410", message: "状态已更新" } });
    }
    if (action === "acceptance") detail.stage = "in_progress";
    if (action === "conclusions") {
      detail.stage = "replied";
      detail.canDispute = own;
      detail.conclusion = { ...body, recordedAt: "2026-12-01T10:00:00Z" };
    }
    if (action === "assignment")
      detail.pendingTransferRequest = {
        requestId: id,
        reason: body.reason,
        requestedBy: teacher,
        requestedAt: "2026-12-01T11:00:00Z",
      };
    return route.fulfill({ json: detail });
  });
  return state;
}

test("教师在工作区筛选被分派的节反馈，受理后提交结论", async ({ page }) => {
  const state = await setup(page);
  await page.goto("/teacher");
  await page.getByRole("link", { name: "反馈处理" }).click();
  await expect(page.getByText(label)).toBeVisible();
  await page.getByRole("button", { name: "处理中" }).click();
  await expect(page.getByText("暂无符合条件的反馈。")).toBeVisible();
  await page.getByRole("button", { name: "待处理" }).click();
  await page.getByRole("link", { name: "处理反馈" }).click();
  await expect(page.getByText(label)).toBeVisible();
  await page.getByRole("button", { name: "受理反馈" }).click();
  await expect(page.getByRole("button", { name: "提交结论" })).toBeDisabled();
  await page.getByLabel("处理结论").fill("已确认单位有误，将统一为摄氏度。");
  await page.getByLabel("处理依据").fill("对照原始测量记录与图表，读数均为摄氏度。");
  await page.getByLabel("需要修订").check();
  await page.getByRole("button", { name: "提交结论" }).click();
  await expect(page.locator(".feedback-reply-result")).toHaveText(
    "已确认单位有误，将统一为摄氏度。",
  );
  expect(state.writes[0]).toMatchObject({ action: "acceptance", revision: "1" });
  expect(state.writes[1]).toMatchObject({
    action: "conclusions",
    body: { needRevision: true, expectedRevision: 2 },
  });
  await page.getByRole("link", { name: "返回反馈处理列表" }).click();
  await expect(page.getByText("暂无分派给你的反馈。")).toBeVisible();
});

test("教师从通知详情申请转派，冲突后重新读取版本并保留待转派状态", async ({ page }) => {
  const state = await setup(page);
  state.conflict = true;
  await page.goto("/feedback/" + id);
  await page.getByText("申请转派", { exact: true }).click();
  await page.getByLabel("转派原因").fill("请课程负责人复核");
  const submit = page.getByRole("button", { name: "提交转派申请" });
  await submit.click();
  await expect(page.getByRole("alert")).toContainText("状态已更新");
  await submit.click();
  await expect(page.getByText("等待管理员转派。")).toBeVisible();
  await page.reload();
  await expect(page.getByText("等待管理员转派。")).toBeVisible();
  await expect(submit).toHaveCount(0);
  expect(state.writes[1].body).toEqual({
    action: "request_transfer",
    reason: "请课程负责人复核",
    expectedRevision: 2,
  });
});

test("学生直达教师反馈队列会被拦截，不请求处理列表", async ({ page }) => {
  const state = await setup(page, "student@example.test");
  await page.goto("/teacher/feedback");
  await expect(page).toHaveURL(/\/forbidden$/u);
  expect(state.reads).toBe(0);
});

test("本人提交且分派给自己的教师保留处理和异议能力", async ({ page }) => {
  await setup(page, "teacher@example.test", true);
  await page.goto("/feedback");
  await page.getByRole("link", { name: "查看详情" }).click();
  await expect(page.getByRole("button", { name: "受理反馈" })).toBeVisible();
  await page.goto("/teacher/feedback");
  await page.getByRole("link", { name: "处理反馈" }).click();
  await page.getByRole("button", { name: "受理反馈" }).click();
  await page.getByLabel("处理结论").fill("已确认");
  await page.getByLabel("处理依据").fill("核对原文");
  await page.getByRole("button", { name: "提交结论" }).click();
  await expect(page.getByRole("heading", { name: "提出异议" })).toBeVisible();
});
