import { mkdirSync } from "node:fs";
import { join } from "node:path";
import { expect } from "@playwright/test";

const UUID_PATTERN = /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/iu;

export function envRequired(name) {
  const value = process.env[name];
  if (typeof value !== "string" || value.trim() === "") {
    throw new Error(`Missing required environment variable ${name}`);
  }
  return value.trim();
}

export function loopbackBaseUrl(name) {
  const raw = envRequired(name).replace(/\/+$/u, "");
  const url = new URL(raw);
  if (url.protocol !== "http:" || !["127.0.0.1", "localhost"].includes(url.hostname)) {
    throw new Error(`${name} must be an http loopback SPA URL`);
  }
  return url.origin;
}

export function requireUuid(value, label) {
  if (typeof value !== "string" || !UUID_PATTERN.test(value)) {
    throw new Error(`${label} must be a UUID`);
  }
  return value;
}

export async function newContext(browser, contexts) {
  const context = await browser.newContext({
    viewport: { width: 1280, height: 900 },
    locale: "zh-CN",
  });
  context.setDefaultTimeout(15_000);
  context.setDefaultNavigationTimeout(30_000);
  contexts.push(context);
  return context;
}

export async function loginUser(page, baseUrl, email, password) {
  await page.goto(`${baseUrl}/login`);
  await expect(page.getByRole("heading", { name: "登录", level: 1 })).toBeVisible();
  await page.getByLabel("邮箱").fill(email);
  await page.getByLabel("密码").fill(password);
  await page.getByRole("button", { name: "登录", exact: true }).click();
  await expect(page).toHaveURL(/\/dashboard$/u);
  await expect(page.getByRole("heading", { name: "学习空间", level: 1 })).toBeVisible();
}

export async function loginAdmin(page, baseUrl, email, password) {
  await page.goto(`${baseUrl}/sign-in`);
  await expect(page.getByRole("heading", { name: "管理员登录" })).toBeVisible();
  await page.getByLabel("邮箱").fill(email);
  await page.getByLabel("密码").fill(password);
  await page.getByRole("button", { name: "登录", exact: true }).click();
  await expect(page).toHaveURL(/\/accounts(?:\?|$)/u);
  await expect(page.getByRole("heading", { name: "账号", exact: true })).toBeVisible();
}

export async function attemptAdminSignIn(page, baseUrl, email, password) {
  await page.goto(`${baseUrl}/sign-in`);
  await page.getByLabel("邮箱").fill(email);
  await page.getByLabel("密码").fill(password);
  await page.getByRole("button", { name: "登录", exact: true }).click();
  await expect(page).toHaveURL(/\/forbidden$/u);
  const heading = page.getByRole("heading", { name: "当前账号无法进入管理端" });
  await expect(heading).toBeVisible();
}

export async function assertSignedInCookies(context) {
  const cookies = await context.cookies();
  const session = cookies.find((cookie) => cookie.name === "__Host-p2_session");
  const csrf = cookies.find((cookie) => cookie.name === "__Host-p2_csrf");
  expect(session).toMatchObject({
    httpOnly: true,
    secure: true,
    sameSite: "Lax",
    path: "/",
  });
  expect(csrf).toMatchObject({
    httpOnly: false,
    secure: true,
    sameSite: "Lax",
    path: "/",
  });
  expect(session.value.length).toBeGreaterThan(20);
  expect(csrf.value.length).toBeGreaterThan(20);
}

export async function csrfToken(context) {
  const cookies = await context.cookies();
  const csrf = cookies.find((cookie) => cookie.name === "__Host-p2_csrf");
  if (!csrf) throw new Error("The real sign-in did not grant the session CSRF cookie");
  return csrf.value;
}

export async function api(page, path, options = {}) {
  const method = options.method ?? "GET";
  const sendCsrf = options.sendCsrf ?? method !== "GET";
  const token = sendCsrf ? await csrfToken(page.context()) : null;
  const headers = options.headers ?? {};
  const body = options.body;
  return await page.evaluate(
    async ({
      path: requestPath,
      method: requestMethod,
      body: payload,
      token: csrf,
      headers: extra,
    }) => {
      const requestHeaders = { ...extra };
      if (payload !== undefined) requestHeaders["Content-Type"] = "application/json";
      if (csrf) requestHeaders["X-CSRF-Token"] = csrf;
      const response = await fetch(`/api/v1${requestPath}`, {
        method: requestMethod,
        credentials: "same-origin",
        headers: requestHeaders,
        ...(payload === undefined ? {} : { body: JSON.stringify(payload) }),
      });
      const text = await response.text();
      let parsed = null;
      if (text !== "") {
        try {
          parsed = JSON.parse(text);
        } catch {
          parsed = text;
        }
      }
      return { status: response.status, body: parsed };
    },
    { path, method, body, token, headers },
  );
}

export async function okApi(page, path, options = {}) {
  const result = await api(page, path, options);
  if (result.status < 200 || result.status >= 300) {
    const body =
      typeof result.body === "object" ? JSON.stringify(result.body) : String(result.body);
    throw new Error(`${options.method ?? "GET"} ${path} returned ${result.status}: ${body}`);
  }
  return result.body;
}

export async function maintenanceAction(page, itemId, body) {
  return await okApi(page, `/maintenance-items/${requireUuid(itemId, "itemId")}/actions`, {
    method: "POST",
    headers: { "Idempotency-Key": crypto.randomUUID() },
    body,
  });
}

export async function notifications(page) {
  return await okApi(page, "/notifications?page=1&size=20");
}

export async function unreadCount(page) {
  const value = await okApi(page, "/notifications/unread-count");
  return value.unreadCount;
}

export async function waitForNotification(page, predicate, options = {}) {
  const excluded = new Set(options.excludeIds ?? []);
  const deadline = Date.now() + (options.timeout ?? 30_000);
  let latest = [];
  while (Date.now() < deadline) {
    const data = await notifications(page);
    latest = data.items;
    const found = data.items.find((item) => !excluded.has(item.notificationId) && predicate(item));
    if (found) return found;
    await page.waitForTimeout(250);
  }
  const label = options.label ?? "predicate";
  throw new Error(`Notification not delivered for ${label}; visible count ${latest.length}`);
}

export async function expectNotificationBadge(page, count) {
  const headerBadge = page.locator(".notification-entry .notification-badge");
  const account = page.getByRole("button", { name: /^账号菜单/ });
  const userWeb = (await page.locator(".notification-entry").count()) === 0;
  if (userWeb) {
    await expect(account.locator(".account-unread-dot")).toHaveCount(count > 0 ? 1 : 0);
    await account.press("Enter");
  }
  const badge = userWeb ? page.locator(".account-popover .notification-badge") : headerBadge;
  if (count === 0) {
    await expect(badge).toHaveCount(0);
  } else {
    await expect(badge.locator(".visually-hidden")).toHaveText(`未读 ${count} 条`);
  }
  if (userWeb) await account.press("Escape");
}

export async function openNotificationsPage(page, baseUrl) {
  await page.goto(`${baseUrl}/notifications`);
  await expect(page.getByRole("heading", { name: "站内通知", level: 1 })).toBeVisible();
}

export async function openNotificationSource(page, baseUrl, notificationId, sourceLabel) {
  await openNotificationsPage(page, baseUrl);
  const data = await notifications(page);
  const index = data.items.findIndex((item) => item.notificationId === notificationId);
  if (index < 0) throw new Error(`Notification ${notificationId} is not on the first page`);
  const expected = data.items[index];
  await expect(page.locator(".notification-item")).toHaveCount(data.items.length);
  const row = page.locator(".notification-item").nth(index);
  await expect(row.locator(".notification-summary")).toHaveText(expected.summary);
  await row.getByRole("button", { name: sourceLabel }).click();
}

export async function expectDetailValue(page, label, value) {
  const row = page.locator(".detail-row").filter({ hasText: label });
  await expect(row.first().locator("dd")).toContainText(value);
}

export async function screenshot(page, directory, filename) {
  mkdirSync(directory, { recursive: true });
  await page.screenshot({ path: join(directory, filename), fullPage: true });
}
