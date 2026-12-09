import { expect, test } from "@playwright/test";
import { mockAdminApi } from "./support/admin-api.mjs";
import { MOCK_ENTRY_TOKEN, MOCK_PASSWORD } from "./support/admin-server.mjs";
import { expectAccountList, signIn } from "./support/flow.mjs";
import {
  ADMIN_TOKEN,
  INVITEE,
  TEACHER_TOKEN,
  createInvitationFlow,
} from "./support/invitation-flow.mjs";

async function submit(page, confirmation = MOCK_PASSWORD) {
  await page.getByLabel("昵称").fill("新管理员");
  await page.getByLabel("密码", { exact: true }).fill(MOCK_PASSWORD);
  await page.getByLabel("确认密码").fill(confirmation);
  await page.getByRole("button", { name: "激活账号", exact: true }).click();
}

test("激活链接保留原始 token，先检查状态再以管理端角色提交", async ({ page }) => {
  const invitations = createInvitationFlow();
  const server = await mockAdminApi(page, { invitations });
  await page.goto(`/activate?token=${ADMIN_TOKEN}&inviteRole=TEACHER&email=other%40example.test`);
  await expect(page).toHaveURL(new RegExp(`/activate\\?token=${ADMIN_TOKEN}`));
  await expect(page.getByRole("form", { name: "激活管理员账号" })).toBeVisible();
  await expect(page.getByRole("button", { name: "重新获取邀请链接" })).toHaveCount(0);
  expect(invitations.statusRequests).toHaveLength(1);
  expect(invitations.statusRequests[0].body).toEqual({ token: ADMIN_TOKEN });
  expect(invitations.statusRequests[0].headers["x-csrf-token"]).toBe(MOCK_ENTRY_TOKEN);
  await expect(page.getByLabel(/邮箱|验证码/)).toHaveCount(0);
  expect(new URL(page.url()).searchParams.get("token")).toBe(ADMIN_TOKEN);
  await submit(page, "another-password");
  await expect(page.getByText("两次输入的密码不一致。")).toBeVisible();
  expect(invitations.requests).toHaveLength(0);
  await submit(page);
  await expect(page).toHaveURL(/\/sign-in$/);
  await expect(page.getByText("管理员账号已激活，请登录。")).toBeVisible();
  expect(invitations.requests[0].body).toEqual({
    token: ADMIN_TOKEN,
    inviteRole: "ADMIN",
    displayName: "新管理员",
    password: MOCK_PASSWORD,
  });
  expect(invitations.requests[0].headers["x-csrf-token"]).toBe(MOCK_ENTRY_TOKEN);
  expect(server.state.session).toBeNull();
  await signIn(page, { email: INVITEE });
  await expectAccountList(page);
});

test("已有普通会话的管理员激活成功后回到登录页而不是 forbidden", async ({ page }) => {
  const invitations = createInvitationFlow();
  const server = await mockAdminApi(page, { invitations });
  server.signInAs("STUDENT");
  await page.goto(`/activate?token=${ADMIN_TOKEN}`);
  await submit(page);
  await expect(page).toHaveURL(/\/sign-in$/);
  await expect(page.getByRole("heading", { name: "管理员登录" })).toBeVisible();
  expect(server.state.session).toBeNull();
});

test("教师链接不能激活管理员，也不显示匿名恢复表单", async ({ page }) => {
  const invitations = createInvitationFlow();
  await mockAdminApi(page, { invitations });
  await page.goto(`/activate?token=${TEACHER_TOKEN}`);
  await expect(page.getByRole("form", { name: "激活管理员账号" })).toHaveCount(0);
  await expect(page.getByRole("heading", { name: "邀请链接不可用" })).toBeVisible();
  await expect(page.getByText(/该邀请链接不属于管理员账号/)).toBeVisible();
  await expect(page.getByLabel("受邀邮箱")).toHaveCount(0);
  expect(invitations.statusRequests[0].body).toEqual({ token: TEACHER_TOKEN });
  expect(invitations.requests).toHaveLength(0);
});

test("过期链接在原位切换为绑定令牌的补发表单", async ({ page }) => {
  const invitations = createInvitationFlow();
  invitations.expire();
  await mockAdminApi(page, { invitations });
  await page.goto(`/activate?token=${ADMIN_TOKEN}`);
  await expect(page.getByRole("form", { name: "激活管理员账号" })).toHaveCount(0);
  await expect(page.getByLabel("受邀邮箱")).toBeVisible();
  expect(invitations.statusRequests[0].body).toEqual({ token: ADMIN_TOKEN });
  await page.getByLabel("受邀邮箱").fill(INVITEE);
  await page.getByRole("button", { name: "发送邀请链接" }).click();
  await expect(page.getByText(/补发申请已提交/)).toBeVisible();
  const resend = invitations.requests.filter(
    (request) => request.path === "/account/invitations/resend",
  );
  expect(resend).toHaveLength(1);
  expect(resend[0].body).toEqual({ token: ADMIN_TOKEN, email: INVITEE });
  expect(resend[0].headers["x-csrf-token"]).toBe(MOCK_ENTRY_TOKEN);
  expect(invitations.currentToken).not.toBe(ADMIN_TOKEN);
});

test("过期链接补发时邮箱不匹配会拒绝且不声称已发送", async ({ page }) => {
  const invitations = createInvitationFlow();
  invitations.expire();
  await mockAdminApi(page, { invitations });
  await page.goto(`/activate?token=${ADMIN_TOKEN}`);
  await page.getByLabel("受邀邮箱").fill("someone-else@example.test");
  await page.getByRole("button", { name: "发送邀请链接" }).click();
  await expect(
    page
      .getByRole("form", { name: "重新获取管理员邀请链接" })
      .getByText("该邮箱与邀请链接不匹配，或邀请已失效。"),
  ).toBeVisible();
  await expect(page.getByText(/补发申请已提交/)).toHaveCount(0);
  expect(invitations.currentToken).toBe(ADMIN_TOKEN);
});

test("未知的管理员邀请只显示无效说明", async ({ page }) => {
  const invitations = createInvitationFlow();
  invitations.invalidate();
  await mockAdminApi(page, { invitations });
  await page.goto(`/activate?token=${ADMIN_TOKEN}`);
  await expect(page.getByRole("heading", { name: "邀请链接不可用" })).toBeVisible();
  await expect(page.getByText(/该邀请链接无效、已过期或已使用/)).toBeVisible();
  await expect(page.getByRole("link", { name: "返回" })).toBeVisible();
  await expect(page.getByLabel("受邀邮箱")).toHaveCount(0);
  await expect(page.getByRole("form", { name: "激活管理员账号" })).toHaveCount(0);
});

test("过期链接可原位补发，收件人可在另一个浏览器上下文激活新链接", async ({
  browser,
  baseURL,
  page,
}) => {
  const invitations = createInvitationFlow();
  invitations.expire();
  await mockAdminApi(page, { invitations });
  await page.goto(`/activate?token=${ADMIN_TOKEN}`);
  await page.getByLabel("受邀邮箱").fill(INVITEE);
  await page.getByRole("button", { name: "发送邀请链接" }).click();
  await expect(page.getByText(/补发申请已提交/)).toBeVisible();
  await expect(page.getByRole("button", { name: /秒后重试/ })).toBeDisabled();
  expect(invitations.requests[0].body).toEqual({ token: ADMIN_TOKEN, email: INVITEE });

  const recipient = await browser.newContext({ baseURL });
  try {
    const other = await recipient.newPage();
    const server = await mockAdminApi(other, { invitations });
    await other.goto(`/activate?token=${ADMIN_TOKEN}`);
    await expect(other.getByRole("heading", { name: "邀请链接不可用" })).toBeVisible();
    await expect(other.getByRole("form", { name: "激活管理员账号" })).toHaveCount(0);
    await other.goto(`/activate?token=${invitations.currentToken}`);
    await submit(other);
    await expect(other).toHaveURL(/\/sign-in$/);
    expect(server.state.session).toBeNull();
    expect(invitations.currentToken).toBeUndefined();
  } finally {
    await recipient.close();
  }
});

test("通用恢复使用服务端等待时间且不自动重放", async ({ page }) => {
  const invitations = createInvitationFlow();
  invitations.expire();
  invitations.rateLimitNext(35);
  await mockAdminApi(page, { invitations });
  await page.goto(`/activate?token=${ADMIN_TOKEN}`);
  await expect(page).toHaveURL(new RegExp(`/activate\\?token=${ADMIN_TOKEN}`));
  await expect(page.getByLabel("受邀邮箱")).toBeVisible();
  await page.getByLabel("受邀邮箱").fill(INVITEE);
  await page.getByRole("button", { name: "发送邀请链接" }).click();
  await expect(page.getByRole("region", { name: "通知" }).getByText(/35 秒后可重试/)).toBeVisible();
  await expect(page.getByRole("button", { name: /秒后重试/ })).toBeDisabled();
  expect(invitations.requests).toHaveLength(1);
});

test("没有邀请 token 时直接返回登录页", async ({ page }) => {
  const invitations = createInvitationFlow();
  await mockAdminApi(page, { invitations });
  await page.goto("/activate");
  await expect(page).toHaveURL(/\/sign-in$/);
  await expect(page.getByLabel("受邀邮箱")).toHaveCount(0);
});
