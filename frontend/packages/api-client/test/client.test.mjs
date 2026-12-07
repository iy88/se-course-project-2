import assert from "node:assert/strict";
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
