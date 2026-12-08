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

test("激活链接以管理端角色提交，不保留凭证，并回到本站登录", async ({ page }) => {
  const invitations = createInvitationFlow();
  const server = await mockAdminApi(page, { invitations });
  await page.goto(`/activate?token=${ADMIN_TOKEN}&inviteRole=TEACHER&email=other%40example.test`);
  await expect(page).toHaveURL(/\/activate$/);
  await expect(page.getByLabel(/邮箱|验证码/)).toHaveCount(0);
  expect(await page.evaluate(() => [localStorage.length, sessionStorage.length])).toEqual([0, 0]);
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

test("教师链接不能激活管理员，提示浮层保留输入", async ({ page }) => {
  const invitations = createInvitationFlow();
  await mockAdminApi(page, { invitations });
  await page.goto(`/activate?token=${TEACHER_TOKEN}`);
  const form = page.getByRole("form", { name: "激活管理员账号" });
  await expect(form).toBeVisible();
  const position = await form.boundingBox();
  await submit(page);
  const notification = page.getByRole("region", { name: "通知" });
  await expect(notification.getByText(/邀请链接无效/)).toBeVisible();
  await expect(page.getByLabel("昵称")).toHaveValue("新管理员");
  await expect.poll(() => form.boundingBox()).toEqual(position);
  await notification.getByRole("button", { name: "关闭通知" }).click();
  await expect(notification.getByText(/邀请链接无效/)).toHaveCount(0);
  expect(invitations.currentToken).toBe(ADMIN_TOKEN);
});

test("收件人重新获取链接后可在另一个浏览器上下文激活", async ({ browser, baseURL, page }) => {
  const invitations = createInvitationFlow();
  await mockAdminApi(page, { invitations });
  await page.goto("/activate");
  await page.getByLabel("受邀邮箱").fill(INVITEE);
  await page.getByRole("button", { name: "发送邀请链接" }).click();
  await expect(page.getByText(/若该邮箱有有效邀请/)).toBeVisible();
  await expect(page.getByRole("button", { name: /秒后重试/ })).toBeDisabled();
  expect(invitations.requests[0].body).toEqual({ email: INVITEE, purpose: "INVITE_ADMIN" });

  const recipient = await browser.newContext({ baseURL });
  try {
    const other = await recipient.newPage();
    const server = await mockAdminApi(other, { invitations });
    await other.goto(`/activate?token=${ADMIN_TOKEN}`);
    await submit(other);
    await expect(other.getByText(/邀请链接无效/)).toBeVisible();
    await other.goto(`/activate?token=${invitations.currentToken}`);
    await submit(other);
    await expect(other).toHaveURL(/\/sign-in$/);
    expect(server.state.session).toBeNull();
    expect(invitations.currentToken).toBeUndefined();
  } finally {
    await recipient.close();
  }
});

test("重新获取链接使用服务端等待时间且不自动重放", async ({ page }) => {
  const invitations = createInvitationFlow();
  invitations.rateLimitNext(35);
  await mockAdminApi(page, { invitations });
  await page.goto("/activate?token=invalid");
  await expect(page).toHaveURL(/\/activate$/);
  await page.getByLabel("受邀邮箱").fill(INVITEE);
  await page.getByRole("button", { name: "发送邀请链接" }).click();
  await expect(page.getByRole("region", { name: "通知" }).getByText(/35 秒后可重试/)).toBeVisible();
  await expect(page.getByRole("button", { name: /秒后重试/ })).toBeDisabled();
  expect(invitations.requests).toHaveLength(1);
});
