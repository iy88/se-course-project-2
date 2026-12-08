import { expect, test } from "@playwright/test";
import { accounts, createAccountDouble, csrfToken } from "./support/fake-account-api.mjs";

const password = "lifecycle-pass-123";
const email = "student@example.test";
const id = "10000000-0000-4000-8000-000000000001";
const otherId = "10000000-0000-4000-8000-000000000002";
const expiry = "2027-01-06T02:00:00Z";
const cooldown = { resendAfterSeconds: 0 };
const offer = { verificationId: id, expiresAt: expiry };
const ok = (route, json, status = 200) => route.fulfill({ status, json });

async function fields(page) {
  await page.getByLabel("昵称").fill("小周");
  await page.getByLabel("密码", { exact: true }).fill(password);
  await page.getByLabel("确认密码").fill(password);
  await page.getByLabel("验证码", { exact: true }).fill("123456");
}

test("registers via entry CSRF, validates password confirmation, and returns to the deep link's login", async ({
  page,
}, info) => {
  const server = createAccountDouble();
  await server.attach(page);
  let registration;
  await page.route("**/api/v1/account/email-verifications", (route) => {
    expect(route.request().headers()["x-csrf-token"]).toBe(csrfToken);
    expect(route.request().postDataJSON()).toEqual({ purpose: "REGISTER", email });
    return ok(route, cooldown, 202);
  });
  await page.route("**/api/v1/accounts", (route) => {
    expect(route.request().headers()["x-csrf-token"]).toBe(csrfToken);
    registration = route.request().postDataJSON();
    return ok(route, { accountId: id, email }, 201);
  });
  await page.goto("/account");
  await page.getByRole("link", { name: "注册账号" }).click();
  await page.screenshot({ path: info.outputPath("registration.png"), fullPage: true });
  await page.getByLabel("邮箱").fill(email);
  await page.getByRole("button", { name: "发送验证码" }).click();
  await expect(page.getByText("验证码发送请求已提交。若该邮箱可用，请查收邮件。")).toBeVisible();
  await fields(page);
  await page.getByLabel("确认密码").fill("different-pass");
  await page.getByRole("button", { name: "注册", exact: true }).click();
  await expect(page.locator('[data-sonner-toast][data-type="error"]')).toHaveText(
    "两次输入的密码不一致。",
  );
  expect(registration).toBeUndefined();
  await page.getByLabel("确认密码").fill(password);
  await page.getByRole("button", { name: "注册", exact: true }).click();
  await expect(page.getByText("注册成功，请登录。")).toBeVisible();
  expect(new URL(page.url()).searchParams.get("redirect")).toBe("/account");
  expect(registration).toEqual({
    email,
    verificationCode: "123456",
    displayName: "小周",
    password,
  });
});

test("recovery submits a previously sent code after reload and preserves retry idempotency", async ({
  page,
}, info) => {
  const server = createAccountDouble();
  await server.attach(page);
  const keys = [];
  await page.route("**/api/v1/account/email-verifications", (route) => {
    expect(route.request().postDataJSON()).toEqual({ purpose: "PASSWORD_RESET", email });
    expect(route.request().headers()["idempotency-key"]).toBeTruthy();
    return ok(route, { purpose: "PASSWORD_RESET", requests: [offer], ...cooldown }, 202);
  });
  await page.route("**/api/v1/account/password-resets", (route) => {
    keys.push(route.request().headers()["idempotency-key"]);
    expect(route.request().postDataJSON()).toEqual({
      email,
      code: "123456",
      newPassword: password,
    });
    return keys.length === 1 ? route.abort() : route.fulfill({ status: 204 });
  });
  await page.goto("/login");
  await page.getByRole("link", { name: "忘记密码？" }).click();
  await page.screenshot({ path: info.outputPath("recovery.png"), fullPage: true });
  await page.getByLabel("邮箱").fill(email);
  await page.getByRole("button", { name: "发送验证码" }).click();
  await expect(page.getByText("验证码发送请求已提交。若该邮箱可用，请查收邮件。")).toBeVisible();
  await page.reload();
  await page.getByLabel("邮箱").fill(email);
  await page.getByLabel("验证码").fill("123456");
  await page.getByLabel("新密码", { exact: true }).fill(password);
  await page.getByLabel("确认密码").fill(password);
  await page.getByRole("button", { name: "重置密码" }).click();
  await expect(page.locator('[data-sonner-toast][data-type="error"]')).toHaveText(
    "服务暂不可用，请稍后重试。",
  );
  await page.getByRole("button", { name: "重置密码" }).click();
  await expect(page.getByText("密码已重置，请使用新密码登录。")).toBeVisible();
  expect(keys).toHaveLength(2);
  expect(keys[0]).toBeTruthy();
  expect(keys[0]).toBe(keys[1]);
});

async function signedIn(page) {
  const server = createAccountDouble();
  server.signInAs(email);
  await server.attach(page);
  return server;
}

test("shows rejection reason, accepts corrected application, and switches to account settings", async ({
  page,
}, info) => {
  await signedIn(page);
  let status = "REJECTED";
  const base = accounts[email].identity;
  const application = () => ({
    applicationId: id,
    applicationStatus: status,
    statement: "我想开设编程课。",
    rejectionReason: status === "REJECTED" ? "请补充授课经历。" : undefined,
    submittedAt: expiry,
    revision: 1,
  });
  await page.route("**/api/v1/account/session", (route) =>
    ok(route, {
      ...base,
      teacherQualificationStatus: status,
      accessLevel: status === "PENDING" ? "PENDING_TEACHER" : "STUDENT",
    }),
  );
  await page.route("**/api/v1/account/teacher-applications?**", (route) =>
    ok(route, { items: [application()], page: 1, size: 10, total: 1 }),
  );
  await page.route("**/api/v1/account/teacher-applications", (route) => {
    expect(route.request().postDataJSON()).toEqual({ statement: "我有两年编程课助教经历。" });
    status = "PENDING";
    return ok(route, application(), 201);
  });
  await page.goto("/account");
  await expect(page.getByRole("heading", { name: "教师资格" })).toBeVisible();
  await expect(
    page.locator(".qualification-status-heading").getByText("未通过", { exact: true }),
  ).toBeVisible();
  await expect(page.getByText("我想开设编程课。")).toBeVisible();
  await expect(page.getByText("请补充授课经历。", { exact: false })).toBeVisible();
  await expect(page.getByRole("button", { name: "提交补充申请" })).toBeVisible();
  await page.screenshot({
    path: info.outputPath("qualification-rejected-account.png"),
    fullPage: true,
  });
  await page.goto("/teacher-qualification-applications");
  await expect(page.getByText("请补充授课经历。", { exact: false })).toBeVisible();
  await page.screenshot({ path: info.outputPath("qualification-rejected.png"), fullPage: true });
  await page.getByLabel("申请说明").fill("我有两年编程课助教经历。");
  await page.getByRole("button", { name: "提交补充申请" }).click();
  await expect(page).toHaveURL(/\/account$/);
  await expect(page.getByRole("heading", { name: "教师资格" })).toBeVisible();
  await expect(
    page.locator(".qualification-status-heading").getByText("审核中", { exact: true }),
  ).toBeVisible();
  await expect(page.getByText("我想开设编程课。")).toBeVisible();
  await page.screenshot({ path: info.outputPath("qualification-pending.png"), fullPage: true });
});

test("updates nickname and both email codes before requiring a new sign-in", async ({
  page,
}, info) => {
  const server = await signedIn(page);
  let profile = {
    accountId: id,
    displayName: "示例学生",
    email,
    emailVerifiedAt: expiry,
    hasAvatar: false,
    revision: 1,
  };
  await page.route("**/api/v1/account/profile", (route) => {
    if (route.request().method() === "PATCH") {
      expect(route.request().postDataJSON()).toEqual({ displayName: "小周", expectedRevision: 1 });
      profile = { ...profile, displayName: "小周", revision: 2 };
    }
    return ok(route, profile);
  });
  let sends = 0;
  await page.route("**/api/v1/account/email-verifications", (route) => {
    expect(route.request().postDataJSON()).toEqual({
      email: "new@example.test",
      purpose: "EMAIL_CHANGE",
    });
    expect(route.request().headers()["idempotency-key"]).toBeTruthy();
    sends += 1;
    return ok(
      route,
      {
        purpose: "EMAIL_CHANGE",
        requests: [
          { ...offer, side: "NEW" },
          { ...offer, verificationId: otherId, side: "OLD" },
        ],
        resendAfterSeconds: sends === 1 ? 60 : 17,
        reused: sends > 1,
      },
      202,
    );
  });
  await page.route("**/api/v1/account/email", (route) => {
    expect(route.request().postDataJSON()).toEqual({
      newEmail: "new@example.test",
      oldCode: "112233",
      newCode: "445566",
    });
    server.state.signedInEmail = null;
    return ok(route, { accountId: id, email: "new@example.test" });
  });
  await page.goto("/account");
  const sendCodes = page.getByRole("button", { name: "向两个邮箱发送验证码" });
  const confirmEmail = page.getByRole("button", { name: "确认更换邮箱" });
  await expect(sendCodes).toBeDisabled();
  await expect(confirmEmail).toBeDisabled();
  await expect(page.getByLabel("昵称")).toHaveValue("示例学生");
  await page.screenshot({ path: info.outputPath("account-settings.png"), fullPage: true });
  await page.getByLabel("昵称").fill("小周");
  await page.getByRole("button", { name: "保存昵称" }).click();
  await expect(page.getByText("昵称已更新。")).toBeVisible();
  await page.getByLabel("新邮箱", { exact: true }).fill("new@example.test");
  await page.getByRole("button", { name: "向两个邮箱发送验证码" }).click();
  await expect(page.getByText("验证码已分别发送至当前邮箱与新邮箱。")).toBeVisible();
  await page.reload();
  await page.getByLabel("新邮箱", { exact: true }).fill("new@example.test");
  await page.getByRole("button", { name: "向两个邮箱发送验证码" }).click();
  await expect(page.getByRole("button", { name: "17 秒后重发" })).toBeDisabled();
  await expect(page.getByText("请查收之前发往当前邮箱与新邮箱的验证码。")).toBeVisible();
  await page.reload();
  await page.getByLabel("新邮箱", { exact: true }).fill("new@example.test");
  await expect(page.getByLabel("当前邮箱验证码")).toBeVisible();
  await page
    .locator('[aria-labelledby="email-settings-title"]')
    .screenshot({ path: info.outputPath("change-email.png") });
  await page.getByLabel("当前邮箱验证码").fill("112233");
  await expect(confirmEmail).toBeDisabled();
  await page.getByLabel("新邮箱验证码").fill("445566");
  await expect(confirmEmail).toBeEnabled();
  await confirmEmail.click();
  await expect(page.getByText("邮箱已更新，请使用新邮箱登录。")).toBeVisible();
});

test("checks the current password and returns to login after password update", async ({
  page,
}, info) => {
  const server = await signedIn(page);
  await page.route("**/api/v1/account/password", (route) => {
    expect(route.request().postDataJSON()).toEqual({
      currentPassword: "mock-pass-1234",
      newPassword: password,
    });
    server.state.signedInEmail = null;
    return route.fulfill({ status: 204 });
  });
  await page.goto("/account");
  await page
    .locator('[aria-labelledby="password-settings-title"]')
    .screenshot({ path: info.outputPath("change-password.png") });
  await expect(page.getByText("使用 12–256 个字符，保存后需要重新登录。")).toBeVisible();
  const save = page.getByRole("button", { name: "保存新密码" });
  const confirmation = page.getByLabel("确认密码");
  await expect(save).toBeDisabled();
  await page.getByLabel("当前密码").fill("mock-pass-1234");
  await page.getByLabel("新密码", { exact: true }).fill(password);
  await expect(save).toBeDisabled();
  await confirmation.fill(password);
  await expect(save).toBeEnabled();
  await confirmation.clear();
  await expect(save).toBeDisabled();
  await confirmation.fill(password);
  await save.click();
  await expect(page.getByText("密码已修改，请重新登录。")).toBeVisible();
});

for (const { path, field, button, status, code, message } of [
  {
    path: "/register",
    field: "邮箱",
    button: "发送验证码",
    status: 409,
    code: "EMAIL_IN_USE",
    message: "该邮箱已注册，请使用其他邮箱。",
  },
  {
    path: "/forgot-password",
    field: "邮箱",
    button: "发送验证码",
    status: 404,
    code: "EMAIL_NOT_REGISTERED",
    message: "该邮箱尚未注册，请核对邮箱地址。",
  },
  {
    path: "/account",
    field: "新邮箱",
    button: "向两个邮箱发送验证码",
    status: 409,
    code: "EMAIL_IN_USE",
    message: "该邮箱已注册，请使用其他邮箱。",
  },
]) {
  test(`${path} explains why a verification code cannot be requested`, async ({ page }) => {
    if (path === "/account") await signedIn(page);
    else await createAccountDouble().attach(page);
    await page.route("**/api/v1/account/email-verifications", (route) =>
      ok(route, { code, message: "The address cannot be used." }, status),
    );
    await page.goto(path);
    await page.getByLabel(field, { exact: true }).fill("other@example.test");
    const send = page.getByRole("button", { name: button, exact: true });
    await send.click();
    await expect(page.getByText(message)).toBeVisible();
    await expect(send).toBeEnabled();
  });
}

async function avatarFilePicker(page, avatar) {
  const base64 = await page.evaluate(() => {
    const canvas = document.createElement("canvas");
    canvas.width = 400;
    canvas.height = 280;
    const drawing = canvas.getContext("2d");
    drawing.fillStyle = "#dbeafe";
    drawing.fillRect(0, 0, 400, 280);
    drawing.fillStyle = "#2563eb";
    drawing.beginPath();
    drawing.arc(200, 140, 82, 0, 2 * Math.PI);
    drawing.fill();
    return canvas.toDataURL("image/png").split(",")[1];
  });
  return async function selectAvatar() {
    const choice = page.waitForEvent("filechooser");
    await avatar.click();
    await (
      await choice
    ).setFiles({
      name: "avatar.png",
      mimeType: "image/png",
      buffer: Buffer.from(base64, "base64"),
    });
  };
}

test("binds an avatar only after signed upload and confirmation; delete sends the new revision", async ({
  page,
}, info) => {
  await signedIn(page);
  const oldProfile = { ...accounts[email].identity, emailVerifiedAt: expiry, hasAvatar: false };
  let current = oldProfile;
  let uploaded = false;
  let confirmed = false;
  await page.route("**/api/v1/account/profile", (route) => ok(route, current));
  await page.route("**/api/v1/account/profile/avatar-uploads", (route) => {
    const body = route.request().postDataJSON();
    expect(body.mediaType).toBe("image/jpeg");
    expect(body.checksumAlgorithm).toBe("SHA-256");
    expect(body.checksum).toMatch(/^[a-f0-9]{64}$/);
    return ok(
      route,
      {
        uploadId: id,
        putUrl: "https://upload.example.test/avatar.jpg",
        requiredHeaders: { "content-type": "image/jpeg" },
        expiresAt: expiry,
      },
      201,
    );
  });
  await page.route("https://upload.example.test/avatar.jpg", (route) => {
    const headers = {
      "access-control-allow-origin": "*",
      "access-control-allow-methods": "PUT",
      "access-control-allow-headers": "content-type",
    };
    if (route.request().method() === "OPTIONS") return route.fulfill({ status: 204, headers });
    expect(route.request().method()).toBe("PUT");
    expect(route.request().headers().cookie).toBeUndefined();
    expect(route.request().headers()["x-csrf-token"]).toBeUndefined();
    uploaded = true;
    return route.fulfill({ status: 200, headers });
  });
  await page.route(`**/api/v1/account/profile/avatar-uploads/${id}/confirm`, (route) => {
    expect(uploaded).toBe(true);
    confirmed = true;
    return ok(route, { uploadReceiptId: id });
  });
  await page.route("**/api/v1/account/profile/avatar", (route) => {
    if (route.request().method() === "GET")
      return ok(route, { url: "https://upload.example.test/view.png", expiresAt: expiry });
    if (route.request().method() === "DELETE") {
      expect(route.request().headers()["if-match"]).toBe('"2"');
      current = { ...current, hasAvatar: false, revision: 3 };
      return route.fulfill({ status: 204 });
    }
    expect(confirmed).toBe(true);
    expect(route.request().postDataJSON()).toEqual({ uploadReceiptId: id, expectedRevision: 1 });
    current = { ...current, hasAvatar: true, revision: 2 };
    return ok(route, current);
  });
  await page.route("https://upload.example.test/view.png", (route) =>
    route.fulfill({
      status: 200,
      contentType: "image/png",
      body: Buffer.from(
        "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+aSfcAAAAASUVORK5CYII=",
        "base64",
      ),
    }),
  );
  await page.goto("/account");
  const avatar = page.getByRole("button", { name: "更换头像" });
  const selectAvatar = await avatarFilePicker(page, avatar);

  await selectAvatar();
  const cropper = page.getByRole("dialog", { name: "裁剪头像" });
  await expect(cropper).toBeVisible();
  await page.screenshot({ path: info.outputPath("avatar-crop.png") });
  await page.keyboard.press("Escape");
  await expect(cropper).toHaveCount(0);
  await expect(avatar).toBeFocused();
  expect(uploaded).toBe(false);
  await selectAvatar();
  await cropper.getByRole("button", { name: "使用这张头像" }).click();
  await expect(page.getByText("头像已更新。")).toBeVisible();
  await page
    .getByRole("heading", { name: "账号资料" })
    .locator("..")
    .screenshot({ path: info.outputPath("avatar.png") });
  const resetAvatar = page.getByRole("button", { name: "恢复默认头像" });
  const avatarBounds = await avatar.boundingBox();
  const resetBounds = await resetAvatar.boundingBox();
  expect(avatarBounds.width).toBeGreaterThan(44);
  expect(resetBounds.y).toBeGreaterThanOrEqual(avatarBounds.y + avatarBounds.height);
  await expect(resetAvatar).toHaveCSS("text-decoration-line", "none");
  await expect(resetAvatar).toHaveCSS("color", "rgb(107, 114, 128)");
  await resetAvatar.hover();
  await expect(resetAvatar).toHaveCSS("color", "rgb(180, 35, 24)");
  await resetAvatar.click();
  await expect(page.getByText("已恢复默认头像。")).toBeVisible();
});
