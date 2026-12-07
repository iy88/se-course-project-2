import { expect, test } from "@playwright/test";
import { createAccountDouble, csrfToken } from "./support/fake-account-api.mjs";

const teacherToken = "TEACHER".padEnd(43, "A");
const adminToken = "ADMIN".padEnd(43, "A");
const activationPath = "**/api/v1/account/invitations/activate";
const verificationPath = "**/api/v1/account/email-verifications";
const password = "invitation-pass-1234";
const invitedAddress = "teacher@example.test";

async function fillActivation(form, confirmation = password) {
  await form.getByLabel("昵称").fill("新教师");
  await form.getByLabel("密码", { exact: true }).fill(password);
  await form.getByLabel("确认密码", { exact: true }).fill(confirmation);
}

test("uses a teacher invitation from the URL without exposing it in the page or storage", async ({
  page,
}, info) => {
  await createAccountDouble().attach(page);
  let activation;
  await page.route(activationPath, (route) => {
    expect(route.request().headers()["x-csrf-token"]).toBe(csrfToken);
    expect(route.request().headers().referer).toBeUndefined();
    activation = route.request().postDataJSON();
    return route.fulfill({ status: 201, json: { email: invitedAddress } });
  });

  await page.goto(`/activate?token=${teacherToken}&inviteRole=ADMIN`);
  await expect(page).toHaveURL(/\/activate$/);
  const form = page.getByRole("form", { name: "激活教师账号" });
  await expect(form.locator("input")).toHaveCount(3);
  await expect(form.getByLabel("邮箱")).toHaveCount(0);
  await expect(form.getByLabel("验证码")).toHaveCount(0);
  const stored = await page.evaluate(() => ({
    history: history.state,
    local: { ...localStorage },
    session: { ...sessionStorage },
  }));
  expect(JSON.stringify(stored)).not.toContain(teacherToken);
  await page.screenshot({ path: info.outputPath("activation.png"), fullPage: true });

  await fillActivation(form, "different-pass");
  await form.getByRole("button", { name: "激活账号" }).click();
  await expect(page.getByText("两次输入的密码不一致。")).toBeVisible();
  expect(activation).toBeUndefined();

  await form.getByLabel("确认密码").fill(password);
  await form.getByRole("button", { name: "激活账号" }).click();
  await expect(page).toHaveURL(/\/login\?notice=activated$/);
  await expect(page.getByText("教师账号已激活，请登录。")).toBeVisible();
  expect(activation).toEqual({
    token: teacherToken,
    inviteRole: "TEACHER",
    displayName: "新教师",
    password,
  });
});

test("an unusable invitation gives the recipient a recovery path without changing role", async ({
  page,
}) => {
  await createAccountDouble().attach(page);
  await page.route(activationPath, (route) => {
    expect(route.request().postDataJSON()).toEqual({
      token: adminToken,
      inviteRole: "TEACHER",
      displayName: "新教师",
      password,
    });
    return route.fulfill({
      status: 422,
      json: { code: "EMAIL_VERIFICATION_INVALID", message: "Invalid invitation" },
    });
  });
  await page.goto(`/activate?token=${adminToken}`);
  const form = page.getByRole("form", { name: "激活教师账号" });
  await fillActivation(form);
  await form.getByRole("button", { name: "激活账号" }).click();
  await expect(page.getByText("邀请链接无效、已过期或已使用。请重新获取链接。")).toBeVisible();
  await expect(page).toHaveURL(/\/activate$/);
  await form.getByRole("button", { name: "重新获取邀请链接" }).click();
  await expect(page.getByLabel("受邀邮箱")).toBeVisible();
  await expect(page.getByLabel("确认密码")).toHaveCount(0);
});

test("login links to activation without a token and resends only from a separate email form", async ({
  page,
}) => {
  await createAccountDouble().attach(page);
  let sent = 0;
  await page.route(verificationPath, (route) => {
    expect(route.request().headers()["x-csrf-token"]).toBe(csrfToken);
    expect(route.request().postDataJSON()).toEqual({
      email: invitedAddress,
      purpose: "INVITE_TEACHER",
    });
    if (++sent === 1) {
      return route.fulfill({
        status: 202,
        json: { resendAfterSeconds: 0 },
      });
    }
    return route.fulfill({
      status: 429,
      headers: { "retry-after": "45" },
      json: { code: "EMAIL_VERIFICATION_RATE_LIMITED", message: "Try later." },
    });
  });
  await page.goto("/login");
  await page.getByRole("link", { name: "已收到教师邀请？去激活" }).click();
  await expect(page).toHaveURL(/\/activate$/);
  await expect(page.getByRole("button", { name: "激活账号" })).toHaveCount(0);
  await page.getByLabel("受邀邮箱").fill(invitedAddress);
  await page.getByRole("button", { name: "发送邀请链接" }).click();
  await expect(
    page.getByText("请求已提交。若该邮箱有有效邀请，请查收新的激活链接。"),
  ).toBeVisible();
  await page.getByRole("button", { name: "发送邀请链接" }).click();
  await expect(page.getByText("操作频繁，请在 45 秒后重试。")).toBeVisible();
  await expect(page.getByRole("button", { name: /秒后重试/ })).toBeDisabled();
});

test("recovers entry-context 503 in the activation body without putting the token back in the URL", async ({
  page,
}) => {
  const server = createAccountDouble();
  server.fail({ entry: { status: 503, code: "DEPENDENCY_UNAVAILABLE", message: "Unavailable" } });
  await server.attach(page);
  await page.goto(`/activate?token=${teacherToken}`);
  await expect(page).toHaveURL(/\/activate$/);
  const header = page.getByRole("banner");
  const main = page.getByRole("main");
  await expect(header.getByRole("alert")).toHaveCount(0);
  await expect(main.getByRole("alert")).toContainText("暂时无法激活");
  await expect(main.getByRole("button", { name: "激活账号" })).toHaveCount(0);
  server.clearFailures();
  await main.getByRole("button", { name: "重试" }).click();
  await expect(main.getByRole("button", { name: "激活账号" })).toBeVisible();
  await expect(page).toHaveURL(/\/activate$/);
});
