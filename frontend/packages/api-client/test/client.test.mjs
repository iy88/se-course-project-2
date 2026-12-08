import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import {
  accountLifecycleFixtures,
  invitationActivationFixtures,
} from "@project2/contracts/account-fixtures";
import { test } from "node:test";
import axios, { AxiosError } from "axios";
import { ApiError, createApiClient } from "../src/index.ts";

test("routes browser requests through the same API prefix and selects CSRF mode", async (t) => {
  const adapter = t.mock.fn(async (config) => ({ data: config, status: 200, headers: {}, config }));
  t.mock.method(
    axios,
    "create",
    (config) =>
      new axios.Axios({
        ...axios.defaults,
        ...config,
        adapter,
      }),
  );

  const { account, request } = createApiClient();
  const read = await account.session();
  assert.equal(read.baseURL, "/api/v1");
  assert.equal(read.withCredentials, true);
  assert.equal(read.withXSRFToken, false);

  const write = await request("/skeleton/examples", { method: "POST" });
  assert.equal(write.withXSRFToken, true);
  assert.equal(write.xsrfCookieName, "__Host-p2_csrf");

  const login = await account.signIn(
    { email: "sample@example.test", password: "example" },
    "entry-token",
  );
  assert.equal(login.withXSRFToken, false);
  assert.equal(login.headers.get("X-CSRF-Token"), "entry-token");

  const logout = await account.signOut();
  assert.equal(logout.withXSRFToken, false);
  assert.equal(logout.headers.has("X-CSRF-Token"), false);

  for (const path of [
    "https://example.test/",
    "//example.test",
    "/../account",
    "/%2e%2e/account",
  ]) {
    await assert.rejects(request(path), TypeError);
  }
  assert.equal(adapter.mock.callCount(), 4);
});

test("normalizes flat API errors and reports only protected 401s to the caller", async (t) => {
  let status = 401;
  const adapter = async (config) => {
    throw new AxiosError("HTTP failure", undefined, config, undefined, {
      status,
      headers: { "x-request-id": "header-id" },
      config,
      data: {
        code: "SAMPLE",
        message: "Sample error",
        details: { field: "name" },
        traceId: "body-id",
      },
    });
  };
  t.mock.method(
    axios,
    "create",
    (config) =>
      new axios.Axios({
        ...axios.defaults,
        ...config,
        adapter,
      }),
  );

  const unauthorized = t.mock.fn();
  const api = createApiClient(unauthorized);
  await assert.rejects(api.request("/skeleton/examples"), (error) => {
    assert.ok(error instanceof ApiError);
    assert.equal(error.status, 401);
    assert.equal(error.code, "SAMPLE");
    assert.deepEqual(error.details, { field: "name" });
    assert.equal(error.traceId, "body-id");
    return true;
  });
  await assert.rejects(api.account.session(), { status: 401 });
  status = 503;
  await assert.rejects(api.request("/skeleton/examples"), { status: 503 });
  assert.equal(unauthorized.mock.callCount(), 1);
});

test("exposes positive Retry-After seconds on entry and login rate limits", async (t) => {
  let status = 429;
  let retryAfter;
  const adapter = async (config) => {
    throw new AxiosError("HTTP failure", undefined, config, undefined, {
      status,
      headers: retryAfter === undefined ? {} : { "Retry-After": retryAfter },
      config,
      data: { code: "ACCOUNT_ENTRY_RATE_LIMITED", message: "Try again later" },
    });
  };
  t.mock.method(
    axios,
    "create",
    (config) => new axios.Axios({ ...axios.defaults, ...config, adapter }),
  );

  const { account } = createApiClient();
  retryAfter = " 23 ";
  await assert.rejects(account.entryContext(), { status: 429, retryAfterSeconds: 23 });
  await assert.rejects(
    account.signIn({ email: "sample@example.test", password: "example" }, "entry-token"),
    { status: 429, retryAfterSeconds: 23 },
  );

  for (const bad of [
    undefined,
    "0",
    "-1",
    "3.5",
    "9007199254740992",
    "Wed, 09 Dec 2026 10:00:00 GMT",
  ]) {
    retryAfter = bad;
    await assert.rejects(account.entryContext(), { status: 429, retryAfterSeconds: undefined });
  }
  status = 503;
  retryAfter = "23";
  await assert.rejects(account.entryContext(), { status: 503, retryAfterSeconds: undefined });
});

test("lifecycle requests keep entry and session CSRF separate and carry conditional headers", async (t) => {
  t.mock.method(
    axios,
    "create",
    (config) =>
      new axios.Axios({
        ...axios.defaults,
        ...config,
        adapter: async (c) => ({ data: c, status: 200, headers: {}, config: c }),
      }),
  );
  const { account, adminAccounts } = createApiClient();
  const entry = await account.requestPasswordResetCode(
    { email: "learner@example.test", purpose: "PASSWORD_RESET" },
    "entry-token",
    "reset-request",
  );
  assert.equal(entry.headers.get("Idempotency-Key"), "reset-request");
  assert.equal(entry.headers.get("X-CSRF-Token"), "entry-token");
  assert.equal(entry.withXSRFToken, false);
  const change = await account.requestEmailChangeCodes(
    { email: "new@example.test", purpose: "EMAIL_CHANGE" },
    "change-request",
  );
  assert.equal(change.headers.get("Idempotency-Key"), "change-request");
  assert.equal(change.headers.has("X-CSRF-Token"), false);
  assert.equal(change.withXSRFToken, true);
  const remove = await account.deleteAvatar(8);
  assert.equal(remove.headers.get("If-Match"), '"8"');
  assert.equal(remove.withXSRFToken, true);
  const status = await adminAccounts.disable("321b7460-5544-409a-9766-1618f40760cd", {
    expectedRevision: 9,
  });
  assert.equal(status.url, "/admin/accounts/321b7460-5544-409a-9766-1618f40760cd/disable");
  assert.equal(status.withXSRFToken, true);
  assert.deepEqual(JSON.parse(status.data), { expectedRevision: 9 });
  const list = await adminAccounts.list({ accountStatus: "DISABLED", page: 1 });
  assert.equal(list.url, "/admin/accounts");
  assert.deepEqual(list.params, { accountStatus: "DISABLED", page: 1 });
  assert.throws(() => adminAccounts.detail(".."), TypeError);
  assert.throws(() => account.deleteAvatar(1.5), TypeError);
});

test("A-19 submits the invitation token and role while A-18 resends by email", async (t) => {
  t.mock.method(
    axios,
    "create",
    (config) =>
      new axios.Axios({
        ...axios.defaults,
        ...config,
        adapter: async (c) => ({ data: c, status: 200, headers: {}, config: c }),
      }),
  );
  const { account } = createApiClient();
  for (const body of Object.values(invitationActivationFixtures)) {
    const request = await account.activateInvitation(body, "entry-csrf");
    assert.equal(request.method, "post");
    assert.equal(request.url, "/account/invitations/activate");
    assert.equal(request.headers.get("X-CSRF-Token"), "entry-csrf");
    assert.equal(request.withXSRFToken, false);
    assert.deepEqual(JSON.parse(request.data), body);
    assert.deepEqual(Object.keys(body), ["token", "inviteRole", "displayName", "password"]);
  }
  const body = { email: "admin@example.test", purpose: "INVITE_ADMIN" };
  const resend = await account.requestEntryCode(body, "entry-csrf");
  assert.equal(resend.url, "/account/email-verifications");
  assert.deepEqual(JSON.parse(resend.data), body);
});

test("the published lifecycle contract covers I01 without quota or internal handoff routes", () => {
  const doc = JSON.parse(
    readFileSync(
      new URL(
        "../../../../backend/backend-app/src/main/resources/static/openapi.json",
        import.meta.url,
      ),
      "utf8",
    ),
  );
  const activation = doc.components.schemas.ActivateInvitationRequest;
  assert.deepEqual(activation.required, ["token", "inviteRole", "displayName", "password"]);
  assert.deepEqual(activation.properties.inviteRole.enum, ["TEACHER", "ADMIN"]);
  assert.equal(activation.properties.token.writeOnly, true);
  for (const fixture of Object.values(invitationActivationFixtures)) {
    assert.match(fixture.token, new RegExp(activation.properties.token.pattern));
  }

  const operations = Object.values(doc.paths).flatMap((item) => Object.values(item));
  assert.equal(operations.length, 28);
  assert.equal(new Set(operations.map((operation) => operation.operationId)).size, 28);
  for (const number of [
    1, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 18, 19, 20, 21, 22, 23, 24, 25, 26, 27, 28,
  ]) {
    const id = "A-" + String(number).padStart(2, "0") + " ";
    assert.ok(
      operations.some(
        (operation) =>
          operation.summary?.startsWith(id) && operation["x-implementation-status"] === "planned",
      ),
      id,
    );
  }
  assert.equal(
    Object.keys(doc.paths).some((path) => path.includes("llm-quota")),
    false,
  );
  assert.equal(
    Object.hasOwn(accountLifecycleFixtures.adminAccounts.items[0], "quotaSummary"),
    false,
  );
  assert.deepEqual(
    accountLifecycleFixtures.emailVerification.requests.map((item) => item.side),
    ["OLD", "NEW"],
  );
});
