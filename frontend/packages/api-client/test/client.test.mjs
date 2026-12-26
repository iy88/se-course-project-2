import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { createServer } from "node:http";
import { setTimeout as delay } from "node:timers/promises";
import { accountLifecycleFixtures, invitationActivationFixtures } from "./account-fixtures.ts";
import { test } from "node:test";
import axios, { AxiosError } from "axios";
import {
  ApiError,
  courseHref,
  createApiClient,
  parseCourseReadingPath,
  sectionReferenceHref,
} from "../src/index.ts";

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

test("reads the current account quota from its read-only session route", async (t) => {
  const adapter = t.mock.fn(async (config) => ({
    data: accountLifecycleFixtures.llmQuota,
    status: 200,
    headers: {},
    config,
  }));
  t.mock.method(
    axios,
    "create",
    (config) => new axios.Axios({ ...axios.defaults, ...config, adapter }),
  );

  const { account } = createApiClient();
  const result = await account.llmQuota();
  assert.equal(result.accountId, accountLifecycleFixtures.llmQuota.accountId);
  const request = adapter.mock.calls[0].arguments[0];
  assert.equal(request.url, "/account/llm-quota");
  assert.equal(request.method?.toLowerCase(), "get");
  assert.equal(request.params, undefined);
  assert.equal(request.data, undefined);
  assert.equal(request.withXSRFToken, false);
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
  const invitations = await adminAccounts.listTeacherInvitations({
    invitationStatus: "EXPIRED",
    page: 1,
  });
  assert.equal(invitations.url, "/admin/accounts/teachers");
  assert.deepEqual(invitations.params, { invitationStatus: "EXPIRED", page: 1 });
  const cancel = await adminAccounts.cancelTeacherInvitation(
    "321b7460-5544-409a-9766-1618f40760cd",
  );
  assert.equal(cancel.url, "/admin/accounts/teachers/321b7460-5544-409a-9766-1618f40760cd/cancel");
  assert.equal(cancel.method, "post");
  const avatar = await adminAccounts.avatarUrl("321b7460-5544-409a-9766-1618f40760cd");
  assert.equal(avatar.url, "/admin/accounts/321b7460-5544-409a-9766-1618f40760cd/avatar");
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

test("A-19 checks the retained invitation token and resends it in place", async (t) => {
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
  const token = "A".repeat(43);
  const status = await account.inspectInvitation({ token }, "entry-csrf");
  assert.equal(status.method, "post");
  assert.equal(status.url, "/account/invitations/status");
  assert.equal(status.headers.get("X-CSRF-Token"), "entry-csrf");
  assert.equal(status.withXSRFToken, false);
  assert.deepEqual(JSON.parse(status.data), { token });

  const resendBody = { token, email: "recipient@example.test" };
  const resend = await account.resendInvitation(resendBody, "entry-csrf");
  assert.equal(resend.method, "post");
  assert.equal(resend.url, "/account/invitations/resend");
  assert.equal(resend.headers.get("X-CSRF-Token"), "entry-csrf");
  assert.equal(resend.withXSRFToken, false);
  assert.deepEqual(JSON.parse(resend.data), resendBody);
});

const echoAdapter = async (config) => ({
  data: config,
  status: 200,
  headers: {},
  config,
});

const createCourseSearchContext = (t) => {
  t.mock.method(
    axios,
    "create",
    (config) => new axios.Axios({ ...axios.defaults, ...config, adapter: echoAdapter }),
  );
  return {
    courses: createApiClient().courses,
    categoryId: "00000000-0000-4000-8000-000000001001",
    tagA: "00000000-0000-4000-8000-000000003001",
    tagB: "00000000-0000-4000-8000-000000003002",
  };
};

test("course keyword search keeps filter shape and carries the query version", async (t) => {
  const { courses, categoryId, tagA, tagB } = createCourseSearchContext(t);

  const keyword = await courses.searchPublic({
    categoryId,
    tagIds: [tagB, tagA, tagB],
    keyword: "  应用   统计 ",
    page: 3,
    size: 12,
  });
  assert.equal(keyword.url, "/public/courses");
  assert.equal(keyword.timeout, 28_000);
  assert.deepEqual(Object.keys(keyword.params).sort(), [
    "categoryId",
    "keyword",
    "page",
    "size",
    "tagIds",
  ]);
  assert.equal(keyword.params.categoryId, categoryId);
  assert.deepEqual(keyword.params.tagIds, [tagA, tagB]);
  assert.equal(keyword.params.keyword, "应用 统计");
  assert.equal(keyword.params.page, 3);
  assert.equal(keyword.params.size, 12);
  // A first search has no version yet and must not send the paging header.
  assert.equal(keyword.headers.has("X-Course-Index-Version"), false);

  // A later page repeats the original filters, changes only the page and carries the version.
  const laterPage = await courses.searchPublic(
    {
      categoryId,
      tagIds: [tagB, tagA],
      keyword: "应用 统计",
      page: 4,
      size: 12,
    },
    { indexVersion: "gtest:7" },
  );
  assert.equal(laterPage.url, "/public/courses");
  assert.deepEqual(Object.keys(laterPage.params).sort(), [
    "categoryId",
    "keyword",
    "page",
    "size",
    "tagIds",
  ]);
  assert.equal(laterPage.params.categoryId, categoryId);
  assert.deepEqual(laterPage.params.tagIds, [tagA, tagB]);
  assert.equal(laterPage.params.keyword, "应用 统计");
  assert.equal(laterPage.params.page, 4);
  assert.equal(laterPage.params.size, 12);
  assert.equal(laterPage.headers.get("X-Course-Index-Version"), "gtest:7");

  const signedIn = await courses.search(
    {
      categoryId,
      tagIds: [tagA],
      keyword: "图",
      page: 2,
      size: 12,
    },
    { indexVersion: "gtest:8" },
  );
  assert.equal(signedIn.url, "/courses");
  assert.equal(signedIn.timeout, 28_000);
  assert.deepEqual(Object.keys(signedIn.params).sort(), [
    "categoryId",
    "keyword",
    "page",
    "size",
    "tagIds",
  ]);
  assert.equal(signedIn.params.categoryId, categoryId);
  assert.equal(signedIn.params.keyword, "图");
  assert.equal(signedIn.params.page, 2);
  assert.equal(signedIn.params.size, 12);
  assert.equal(signedIn.headers.get("X-Course-Index-Version"), "gtest:8");

  assert.throws(() => courses.searchPublic({ keyword: "   " }), TypeError);
  assert.throws(() => courses.searchPublic({ keyword: "图" }, { indexVersion: "" }), TypeError);
});

test("anonymous and signed-in keyword clients tolerate coalesced HTTP responses past ten seconds", async (t) => {
  const response = {
    items: [],
    page: 1,
    size: 12,
    total: 0,
    hasNext: false,
    indexVersion: "test:1",
  };
  const builds = new Map();
  const requests = [];
  const server = createServer(async (request, reply) => {
    const url = new URL(request.url, "http://127.0.0.1");
    const scope = url.pathname + "?" + url.searchParams.get("keyword");
    requests.push(scope);
    if (!builds.has(scope)) builds.set(scope, delay(10_200, response));
    reply.writeHead(200, { "Content-Type": "application/json" });
    reply.end(JSON.stringify(await builds.get(scope)));
  });
  t.after(() => {
    server.closeAllConnections();
    server.close();
  });
  await new Promise((resolve, reject) => {
    server.once("error", reject);
    server.listen(0, "127.0.0.1", resolve);
  });
  const create = axios.create.bind(axios);
  const baseURL = `http://127.0.0.1:${server.address().port}/api/v1`;
  t.mock.method(axios, "create", (config) => create({ ...config, baseURL, proxy: false }));
  const { courses } = createApiClient();
  const query = { keyword: "同词", page: 1, size: 12 };
  const results = await Promise.all([
    courses.searchPublic(query),
    courses.searchPublic(query),
    courses.search(query),
    courses.search(query),
  ]);
  assert.deepEqual(results, Array(4).fill(response));
  assert.equal(requests.length, 4);
  assert.equal(builds.size, 2);
});

test("course directory paging stays keyword-free and omits the query version", async (t) => {
  const { courses, categoryId, tagA, tagB } = createCourseSearchContext(t);

  // The empty-keyword directory never sends the keyword paging header.
  const directory = await courses.searchPublic(
    {
      categoryId,
      tagIds: [tagB, tagA],
      cursor: "12",
      limit: 12,
    },
    { indexVersion: "gtest:7" },
  );
  assert.equal(directory.url, "/public/courses");
  assert.equal(directory.timeout, 10_000);
  assert.deepEqual(Object.keys(directory.params).sort(), [
    "categoryId",
    "cursor",
    "limit",
    "tagIds",
  ]);
  assert.equal(directory.params.cursor, "12");
  assert.equal(directory.params.limit, 12);
  assert.equal(directory.headers.has("X-Course-Index-Version"), false);

  const signedInDirectory = await courses.search(
    { page: 4, size: 12 },
    { indexVersion: "gtest:8" },
  );
  assert.equal(signedInDirectory.url, "/courses");
  assert.deepEqual(Object.keys(signedInDirectory.params).sort(), ["page", "size"]);
  assert.equal(signedInDirectory.params.page, 4);
  assert.equal(signedInDirectory.params.size, 12);
  assert.equal(signedInDirectory.headers.has("X-Course-Index-Version"), false);
});

test("course search skips the network when a mount signal aborts synchronously", async (t) => {
  const adapter = t.mock.fn(async (config) => ({ data: config, status: 200, headers: {}, config }));
  t.mock.method(
    axios,
    "create",
    (config) => new axios.Axios({ ...axios.defaults, ...config, adapter }),
  );
  const { courses } = createApiClient();

  const directoryController = new AbortController();
  const directory = courses.searchPublic(
    { cursor: "12", limit: 12 },
    { signal: directoryController.signal },
  );
  directoryController.abort();
  await assert.rejects(directory, { name: "AbortError" });

  const keywordController = new AbortController();
  const keyword = courses.search({ keyword: "图" }, { signal: keywordController.signal });
  keywordController.abort();
  await assert.rejects(keyword, { name: "AbortError" });
  assert.equal(adapter.mock.callCount(), 0);

  const liveController = new AbortController();
  const sent = await courses.searchPublic({ limit: 12 }, { signal: liveController.signal });
  assert.equal(sent.url, "/public/courses");
  assert.equal(sent.signal, liveController.signal);
  assert.equal(adapter.mock.callCount(), 1);
});

test("the published lifecycle contract covers I01 with only the read-only self quota route", () => {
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
  assert.deepEqual(doc.components.schemas.EntryVerificationRequest.properties.purpose.enum, [
    "REGISTER",
  ]);
  assert.equal(
    doc.paths["/admin/accounts/teachers/{invitationId}/cancel"].post.operationId,
    "cancelTeacherInvitation",
  );

  const allOperations = Object.values(doc.paths).flatMap((item) => Object.values(item));
  const operations = allOperations.filter(
    (operation) =>
      !["I02", "I03"].includes(operation["x-iteration"]) &&
      !["semantic", "practice"].includes(operation["x-feature"]),
  );
  assert.equal(operations.length, 34);
  const practice = allOperations.filter((op) => op["x-feature"] === "practice");
  assert.equal(practice.length, 12);
  for (const op of practice) {
    assert.deepEqual(op.security, [{ session: [] }]);
    assert.equal(op["x-implementation-status"], "implemented");
    assert.ok(op.responses[401] && op.responses[403]);
    assert.ok(op.parameters.every((p) => p.name !== "accountId"));
  }
  assert.ok(!Object.hasOwn(doc.components.schemas.PracticeQuestion.properties, "answer"));
  assert.ok(doc.components.schemas.PracticeItem.required.includes("answer"));
  const semantic = Object.entries(doc.paths).filter(
    ([, item]) => item.get?.["x-feature"] === "semantic",
  );
  assert.deepEqual(semantic.map(([path]) => path).sort(), [
    "/courses/{courseId}/semantic-network",
    "/me/recommendations",
    "/semantic-network",
    "/semantic-network/nodes",
  ]);
  for (const [, item] of semantic) {
    assert.deepEqual(Object.keys(item), ["get"]);
    assert.deepEqual(item.get.security, [{ session: [] }]);
    assert.ok(item.get.responses[401] && item.get.responses[403]);
    assert.ok(item.get.parameters.every((parameter) => parameter.name !== "accountId"));
  }
  assert.equal(
    new Set(allOperations.map((operation) => operation.operationId)).size,
    allOperations.length,
  );
  assert.deepEqual(doc.components.schemas.TeacherInvitationStatus.enum, [
    "PENDING",
    "ACCEPTED",
    "CANCELLED",
    "EXPIRED",
  ]);
  for (const operation of operations) {
    assert.equal(operation["x-implementation-status"], "implemented", operation.operationId);
  }
  assert.equal(
    doc.paths["/admin/accounts/{accountId}/avatar"].get.operationId,
    "getAdminAccountAvatar",
  );
  assert.equal(doc.paths["/admin/accounts/teachers"].post.operationId, "inviteTeacher");
  for (const number of [
    1, 5, 6, 7, 8, 9, 10, 11, 13, 14, 15, 16, 18, 19, 20, 21, 22, 23, 24, 25, 26, 27, 28,
  ]) {
    const id = "A-" + String(number).padStart(2, "0") + " ";
    assert.ok(
      operations.some((operation) => operation.summary?.startsWith(id)),
      id,
    );
  }
  assert.deepEqual(
    Object.keys(doc.paths).filter(
      (path) =>
        path.includes("llm-quota") &&
        !Object.values(doc.paths[path]).some((operation) => operation["x-iteration"] === "I03"),
    ),
    ["/account/llm-quota"],
  );
  assert.deepEqual(Object.keys(doc.paths["/account/llm-quota"]), ["get"]);
  assert.equal(accountLifecycleFixtures.adminAccounts.items[0].quotaSummary.accountResetEpoch, 1);
  assert.deepEqual(
    accountLifecycleFixtures.emailVerification.requests.map((item) => item.side),
    ["OLD", "NEW"],
  );
});

test("I02 navigation uses stable course IDs and a same-origin authorized reference route", () => {
  const id = (n) => `00000000-0000-4000-8000-00000000000${n}`;
  assert.equal(courseHref(id(1)), `/courses/${id(1)}`);
  assert.equal(courseHref(id(1), id(2)), `/courses/${id(1)}/sections/${id(2)}`);
  const url = sectionReferenceHref(
    {
      courseId: id(1),
      sectionId: id(2),
      contentId: id(3),
      referenceId: id(4),
      materialVersionId: id(6),
    },
    id(5),
  );
  assert.ok(url.startsWith(`/api/v1/courses/${id(1)}/sections/${id(2)}/references/${id(4)}/open?`));
  const { searchParams } = new URL(url, "https://test.invalid");
  assert.equal(searchParams.get("contentId"), id(3));
  assert.equal(searchParams.get("visitId"), id(5));
  assert.equal(searchParams.get("versionId"), id(6));
  const withoutVersion = sectionReferenceHref(
    {
      courseId: id(1),
      sectionId: id(2),
      contentId: id(3),
      referenceId: id(4),
    },
    id(5),
  );
  assert.equal(
    new URL(withoutVersion, "https://test.invalid").searchParams.has("versionId"),
    false,
  );
  assert.throws(() => courseHref("//other.invalid"), TypeError);
  assert.deepEqual(parseCourseReadingPath(courseHref(id(1), id(2))), {
    courseId: id(1),
    sectionId: id(2),
  });
  assert.equal(parseCourseReadingPath("//other.invalid"), undefined);
});

test("sign-in only refreshes rejected entry tokens and stops if refresh fails", async (t) => {
  const calls = [];
  let failure;
  const adapter = async (config) => {
    calls.push(config.url);
    const [status, code] =
      config.url === "/account/entry-context" ? [503, "SERVICE_UNAVAILABLE"] : failure;
    throw new AxiosError("HTTP failure", undefined, config, undefined, {
      status,
      config,
      headers: {},
      data: { code },
    });
  };
  t.mock.method(
    axios,
    "create",
    (config) => new axios.Axios({ ...axios.defaults, ...config, adapter }),
  );
  const { account } = createApiClient();
  const signIn = () => account.signIn({ email: "sample@example.test", password: "example" }, "old");
  for (const [status, code] of [
    [401, "INVALID_CREDENTIALS"],
    [403, "ACCOUNT_DISABLED"],
    [429, "ACCOUNT_ENTRY_RATE_LIMITED"],
    [503, "SERVICE_UNAVAILABLE"],
  ]) {
    failure = [status, code];
    await assert.rejects(signIn(), { status, code });
    assert.deepEqual(calls.splice(0), ["/account/session"]);
  }
  failure = [403, "CSRF_INVALID"];
  await assert.rejects(signIn(), { status: 503, code: "SERVICE_UNAVAILABLE" });
  assert.deepEqual(calls, ["/account/session", "/account/entry-context"]);
});
