import { expect, test } from "@playwright/test";
import { createAccountDouble, csrfToken } from "./support/fake-account-api.mjs";

const teacherToken = "TEACHER".padEnd(43, "A");
const adminToken = "ADMIN".padEnd(43, "A");
const unknownToken = "U".repeat(43);
const statusPath = "**/api/v1/account/invitations/status";
const activationPath = "**/api/v1/account/invitations/activate";
const resendPath = "**/api/v1/account/invitations/resend";
const password = "invitation-pass-1234";
const invitedAddress = "teacher@example.test";

async function fillActivation(form, confirmation = password) {
  await form.getByLabel("昵称").fill("新教师");
  await form.getByLabel("密码", { exact: true }).fill(password);
  await form.getByLabel("确认密码", { exact: true }).fill(confirmation);
}

async function inspectStatus(page, response) {
  const requests = [];
  await page.route(statusPath, (route) => {
    expect(route.request().headers()["x-csrf-token"]).toBe(csrfToken);
    requests.push(route.request().postDataJSON());
    return route.fulfill({ status: 200, json: response });
  });
  return requests;
}

test("active teacher invitation keeps its token in the URL while showing activation", async ({
  page,
}, info) => {
  await createAccountDouble().attach(page);
  const statuses = await inspectStatus(page, { status: "ACTIVE", inviteRole: "TEACHER" });
  let activation;
  await page.route(activationPath, (route) => {
    expect(route.request().headers()["x-csrf-token"]).toBe(csrfToken);
    expect(route.request().headers().referer).toBeUndefined();
    activation = route.request().postDataJSON();
    return route.fulfill({ status: 201, json: { email: invitedAddress } });
  });

  await page.goto(`/activate?token=${teacherToken}&inviteRole=ADMIN`);
  await expect(page).toHaveURL(new RegExp(`/activate\\?token=${teacherToken}`));
  const form = page.getByRole("form", { name: "激活教师账号" });
  await expect(form).toBeVisible();
  await expect(page.getByRole("link", { name: "返回" })).toBeVisible();
  await expect(form.locator("input")).toHaveCount(3);
  await expect(form.getByLabel("邮箱")).toHaveCount(0);
  await expect(form.getByLabel("验证码")).toHaveCount(0);
  await expect(form.getByRole("button", { name: "重新获取激活链接" })).toHaveCount(0);
  expect(statuses).toEqual([{ token: teacherToken }]);
  expect(new URL(page.url()).searchParams.get("token")).toBe(teacherToken);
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

test("expired teacher invitation replaces the activation form with a token-bound resend form", async ({
  page,
}) => {
  await createAccountDouble().attach(page);
  await inspectStatus(page, { status: "EXPIRED", inviteRole: "TEACHER" });
  let resend;
  await page.route(resendPath, (route) => {
    expect(route.request().headers()["x-csrf-token"]).toBe(csrfToken);
    resend = route.request().postDataJSON();
    return route.fulfill({ status: 202, json: { resendAfterSeconds: 30 } });
  });

  await page.goto(`/activate?token=${teacherToken}`);
  await expect(page.getByRole("form", { name: "激活教师账号" })).toHaveCount(0);
  const form = page.getByRole("form", { name: "重新获取教师邀请链接" });
  await expect(form).toBeVisible();
  await form.getByLabel("受邀邮箱").fill(invitedAddress);
  await form.getByRole("button", { name: "补发激活邮件" }).click();
  await expect(page.getByText("补发申请已提交。请查收新的教师激活邮件。")).toBeVisible();
  expect(resend).toEqual({ token: teacherToken, email: invitedAddress });
  await expect(page).toHaveURL(new RegExp(`/activate\\?token=${teacherToken}`));
});

test("mismatching teacher email is rejected without claiming a link was sent", async ({ page }) => {
  await createAccountDouble().attach(page);
  await inspectStatus(page, { status: "EXPIRED", inviteRole: "TEACHER" });
  let calls = 0;
  await page.route(resendPath, (route) => {
    calls += 1;
    return route.fulfill({
      status: 422,
      json: { code: "EMAIL_VERIFICATION_INVALID", message: "Invalid invitation" },
    });
  });

  await page.goto(`/activate?token=${teacherToken}`);
  const form = page.getByRole("form", { name: "重新获取教师邀请链接" });
  await form.getByLabel("受邀邮箱").fill("someone-else@example.test");
  await form.getByRole("button", { name: "补发激活邮件" }).click();
  await expect(page.getByText("该邮箱与邀请链接不匹配，或邀请已失效。").first()).toBeVisible();
  await expect(page.getByText(/补发申请已提交/)).toHaveCount(0);
  expect(calls).toBe(1);
});

test("a teacher token that becomes expired during activation switches to the resend form", async ({
  page,
}) => {
  await createAccountDouble().attach(page);
  let statusCalls = 0;
  await page.route(statusPath, (route) =>
    route.fulfill({
      status: 200,
      json:
        ++statusCalls === 1
          ? { status: "ACTIVE", inviteRole: "TEACHER" }
          : { status: "EXPIRED", inviteRole: "TEACHER" },
    }),
  );
  await page.route(activationPath, (route) =>
    route.fulfill({
      status: 422,
      json: { code: "EMAIL_VERIFICATION_INVALID", message: "Invalid invitation" },
    }),
  );

  await page.goto(`/activate?token=${teacherToken}`);
  const form = page.getByRole("form", { name: "激活教师账号" });
  await fillActivation(form);
  await form.getByRole("button", { name: "激活账号" }).click();
  await expect(page.getByRole("form", { name: "重新获取教师邀请链接" })).toBeVisible();
  await expect(page.getByRole("form", { name: "激活教师账号" })).toHaveCount(0);
  expect(statusCalls).toBeGreaterThanOrEqual(2);
});

test("an admin token in the user app is rejected without an anonymous recovery form", async ({
  page,
}) => {
  await createAccountDouble().attach(page);
  const statuses = await inspectStatus(page, { status: "ACTIVE", inviteRole: "ADMIN" });
  let activations = 0;
  await page.route(activationPath, (route) => {
    activations += 1;
    return route.fulfill({ status: 422, json: { code: "EMAIL_VERIFICATION_INVALID" } });
  });

  await page.goto(`/activate?token=${adminToken}`);
  await expect(page.getByRole("heading", { name: "邀请链接不可用" })).toBeVisible();
  await expect(page.getByText(/该邀请链接不属于教师账号/)).toBeVisible();
  await expect(page.getByRole("form", { name: "激活教师账号" })).toHaveCount(0);
  await expect(page.getByLabel("受邀邮箱")).toHaveCount(0);
  expect(statuses).toEqual([{ token: adminToken }]);
  expect(activations).toBe(0);
});

test("an unknown teacher token explains the invalid link without an anonymous recovery form", async ({
  page,
}) => {
  await createAccountDouble().attach(page);
  await inspectStatus(page, { status: "INVALID", inviteRole: null });
  await page.goto(`/activate?token=${unknownToken}`);
  await expect(page.getByRole("heading", { name: "邀请链接不可用" })).toBeVisible();
  await expect(page.getByText(/该邀请链接无效、已过期或已使用/)).toBeVisible();
  await expect(page.getByLabel("受邀邮箱")).toHaveCount(0);
  await expect(page.getByRole("form", { name: "激活教师账号" })).toHaveCount(0);
});

test("opening activation without a token returns to login", async ({ page }) => {
  await createAccountDouble().attach(page);
  await page.goto("/activate");
  await expect(page).toHaveURL(/\/login$/);
  await expect(page.getByLabel("受邀邮箱")).toHaveCount(0);
});

test("recovers entry-context 503 in the activation body while keeping the token in the URL", async ({
  page,
}) => {
  const server = createAccountDouble();
  server.fail({ entry: { status: 503, code: "DEPENDENCY_UNAVAILABLE", message: "Unavailable" } });
  await server.attach(page);
  await inspectStatus(page, { status: "ACTIVE", inviteRole: "TEACHER" });
  await page.goto(`/activate?token=${teacherToken}`);
  await expect(page).toHaveURL(new RegExp(`/activate\\?token=${teacherToken}`));
  const header = page.getByRole("banner");
  const main = page.getByRole("main");
  await expect(header.getByRole("alert")).toHaveCount(0);
  await expect(main.getByRole("alert")).toContainText("暂时无法激活");
  await expect(main.getByRole("button", { name: "激活账号" })).toHaveCount(0);
  server.clearFailures();
  await main.getByRole("button", { name: "重试" }).click();
  await expect(main.getByRole("button", { name: "激活账号" })).toBeVisible();
  await expect(page).toHaveURL(new RegExp(`/activate\\?token=${teacherToken}`));
});
