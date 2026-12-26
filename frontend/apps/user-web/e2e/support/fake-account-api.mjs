// Same-origin test double for the account endpoints used by the user SPA.
// It models the published A-00/A-02/A-03/A-04 contract: entry context with a CSRF token,
// identity recovery, sign-in, sign-out, and injectable failures. Sessions live in memory only,
// so every scenario starts anonymous and no cookie or token is persisted.

const session = {
  issuedAt: "2026-12-07T02:00:00Z",
  absoluteExpiresAt: "2027-01-06T02:00:00Z",
  idleExpiresAt: "2026-12-14T02:00:00Z",
};

function identity(overrides) {
  return {
    accountStatus: "ENABLED",
    revision: 1,
    session,
    ...overrides,
  };
}

export const accounts = {
  "student@example.test": {
    password: "mock-pass-1234",
    identity: identity({
      accountId: "00000000-0000-4000-8000-000000000001",
      displayName: "示例学生",
      email: "student@example.test",
      accessLevel: "STUDENT",
      role: "STUDENT",
      teacherQualificationStatus: "NONE",
    }),
  },
  "teacher@example.test": {
    password: "mock-pass-1234",
    identity: identity({
      accountId: "00000000-0000-4000-8000-000000000002",
      displayName: "示例教师",
      email: "teacher@example.test",
      accessLevel: "TEACHER",
      role: "TEACHER",
      teacherQualificationStatus: "APPROVED",
    }),
  },
  "pending@example.test": {
    password: "mock-pass-1234",
    identity: identity({
      accountId: "00000000-0000-4000-8000-000000000003",
      displayName: "示例待批教师",
      email: "pending@example.test",
      accessLevel: "PENDING_TEACHER",
      role: "STUDENT",
      teacherQualificationStatus: "PENDING",
    }),
  },
  "admin@example.test": {
    password: "mock-pass-1234",
    identity: identity({
      accountId: "00000000-0000-4000-8000-000000000004",
      displayName: "示例管理员",
      email: "admin@example.test",
      accessLevel: "ADMIN",
      role: "ADMIN",
      teacherQualificationStatus: "APPROVED",
    }),
  },
  "disabled@example.test": {
    password: "mock-pass-1234",
    disabled: true,
    identity: identity({
      accountId: "00000000-0000-4000-8000-000000000005",
      displayName: "示例停用账号",
      email: "disabled@example.test",
      accessLevel: "STUDENT",
      role: "STUDENT",
      teacherQualificationStatus: "NONE",
    }),
  },
};

export const csrfToken = "entry-csrf-token";

export function exemptQuota(accountId) {
  return {
    accountId,
    costUnit: "CREDIT",
    quotaMode: "ADMIN_EXEMPT",
    observedAt: "2026-12-24T10:00:00Z",
    fiveHour: { knownCost: 0, callCount: 0, missingCostCount: 0 },
    sevenDay: { knownCost: 7.25, callCount: 4, missingCostCount: 1 },
  };
}

function defaultQuota(accountId) {
  const window = (limit) => ({
    limit,
    settledCost: 0,
    remainingCost: limit,
    windowStartedAt: null,
    windowEndsAt: null,
    quotaWindowState: "UNSTARTED",
  });
  return {
    accountId,
    quotaMode: "STUDENT_OR_TEACHER",
    costUnit: "CREDIT",
    sevenDay: window(6250),
    fiveHour: window(1250),
  };
}

async function attachProfileRoutes(page, state) {
  await page.route("**/api/v1/account/profile", (route) => {
    const identity = accounts[state.signedInEmail]?.identity;
    if (!identity)
      return fail(route, { status: 401, code: "AUTHENTICATION_REQUIRED", message: "需要登录。" });
    const { accountId, displayName, email, revision } = identity;
    return route.fulfill({
      json: {
        accountId,
        displayName: state.displayName ?? displayName,
        email,
        revision,
        hasAvatar: false,
        emailVerifiedAt: session.issuedAt,
      },
    });
  });
  await page.route("**/api/v1/account/llm-quota", (route) => {
    const identity = accounts[state.signedInEmail]?.identity;
    if (!identity) {
      return fail(route, { status: 401, code: "AUTHENTICATION_REQUIRED", message: "需要登录。" });
    }
    if (identity.accessLevel === "ADMIN") {
      return route.fulfill({ json: exemptQuota(identity.accountId) });
    }
    return route.fulfill({ json: defaultQuota(identity.accountId) });
  });
  await page.route("**/api/v1/account/teacher-applications?**", (route) =>
    route.fulfill({ json: { items: [], page: 1, size: 10, total: 0 } }),
  );
  await page.route(/\/api\/v1\/me\/courses(?:\?.*)?$/u, (route) => {
    if (!state.signedInEmail) {
      return fail(route, { status: 401, code: "AUTHENTICATION_REQUIRED", message: "需要登录。" });
    }
    return route.fulfill({ json: { items: [], page: 1, size: 20, total: 0 } });
  });
}

export function createAccountDouble({ displayName } = {}) {
  const state = {
    signedInEmail: null,
    issuedAt: null,
    displayName: displayName ?? null,
    sessionGate: null,
    failure: { entry: null, session: null, signIn: null, signOut: null },
  };

  function withSession(identityView) {
    return {
      ...identityView,
      displayName: state.displayName ?? identityView.displayName,
      session: {
        ...identityView.session,
        issuedAt: state.issuedAt ?? identityView.session.issuedAt,
      },
    };
  }

  return {
    state,
    attach: (page) => attachAccountRoutes(page, state, withSession),
    /** Makes the tab look like it already has a live session, without driving the form. */
    signInAs(email) {
      state.signedInEmail = email;
      state.issuedAt = new Date().toISOString();
    },
    fail(next) {
      Object.assign(state.failure, next);
    },
    clearFailures() {
      state.failure = { entry: null, session: null, signIn: null, signOut: null };
    },
    /** Holds the next session check until the returned function is called. */
    holdSession() {
      let release;
      const promise = new Promise((resolve) => {
        release = resolve;
      });
      state.sessionGate = { promise };
      return () => {
        state.sessionGate = null;
        release();
      };
    },
  };
}

async function attachAccountRoutes(page, state, withSession) {
  await attachEntryContext(page, state);
  await attachProfileRoutes(page, state);
  await page.route(/\/api\/v1\/me\/recommendations(?:\?.*)?$/u, (route) =>
    route.fulfill({
      json: { recommendationAvailability: "EMPTY", computedAt: null, items: [] },
    }),
  );
  await page.route(/\/api\/v1\/me\/recent-courses(?:\?.*)?$/u, (route) =>
    route.fulfill({
      json: { items: [] },
    }),
  );
  await page.route(/\/api\/v1\/me\/recent-browsing(?:\?.*)?$/u, (route) =>
    route.fulfill({
      json: { asOf: new Date().toISOString(), items: [], nextCursor: null },
    }),
  );
  await page.route(/\/api\/v1\/me\/(?:mistakes|favorite-courses|practices)(?:\?.*)?$/u, (route) =>
    route.fulfill({ json: { items: [], page: 1, size: 3, total: 0 } }),
  );
  await page.route(/\/api\/v1\/courses\/[0-9a-f-]+\/favorite$/u, (route) =>
    route.fulfill({ json: { saved: false } }),
  );
  await page.route("**/api/v1/notifications/unread-count", (route) => {
    if (!state.signedInEmail) {
      return fail(route, { status: 401, code: "AUTHENTICATION_REQUIRED", message: "需要登录。" });
    }
    return route.fulfill({ json: { unreadCount: 0 } });
  });
  await page.route("**/api/v1/account/session", async (route) => {
    const request = route.request();
    switch (request.method()) {
      case "POST": {
        if (state.failure.signIn) return fail(route, state.failure.signIn);
        if (request.headers()["x-csrf-token"] !== csrfToken) {
          return route.fulfill({
            status: 403,
            json: { code: "CSRF_INVALID", message: "入口校验已失效。" },
          });
        }
        const body = request.postDataJSON();
        const account = accounts[body.email];
        if (!account || account.password !== body.password) {
          return route.fulfill({
            status: 401,
            json: { code: "INVALID_CREDENTIALS", message: "邮箱或密码不正确。" },
          });
        }
        if (account.disabled) {
          return route.fulfill({
            status: 403,
            json: { code: "ACCOUNT_DISABLED", message: "账号已停用。" },
          });
        }
        state.signedInEmail = body.email;
        state.issuedAt = new Date().toISOString();
        return route.fulfill({ json: withSession(account.identity) });
      }
      case "DELETE": {
        if (state.failure.signOut) return fail(route, state.failure.signOut);
        state.signedInEmail = null;
        state.issuedAt = null;
        return route.fulfill({ status: 204 });
      }
      default: {
        if (state.sessionGate) await state.sessionGate.promise;
        if (state.failure.session) return fail(route, state.failure.session);
        const email = state.signedInEmail;
        if (!email) {
          return route.fulfill({
            status: 401,
            json: { code: "AUTHENTICATION_REQUIRED", message: "需要登录。" },
          });
        }
        return route.fulfill({ json: withSession(accounts[email].identity) });
      }
    }
  });
}

async function attachEntryContext(page, state) {
  await page.route("**/api/v1/account/entry-context", (route) => {
    if (state.failure.entry) return fail(route, state.failure.entry);
    return route.fulfill({
      json: {
        csrfToken,
        expiresAt: new Date(Date.now() + 30 * 60 * 1000).toISOString(),
        limits: { passwordMinLength: 12, passwordMaxLength: 256, displayNameMaxLength: 64 },
      },
    });
  });
}

async function fail(route, failure) {
  // An optional delay keeps a response in flight so tests can observe the in-between state.
  if (failure.delayMs) {
    await new Promise((resolve) => setTimeout(resolve, failure.delayMs));
  }
  return route.fulfill({
    status: failure.status,
    headers:
      failure.retryAfterSeconds === undefined
        ? {}
        : { "retry-after": String(failure.retryAfterSeconds) },
    json: { code: failure.code, message: failure.message },
  });
}
