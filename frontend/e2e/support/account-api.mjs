export async function mockAccountApi(page, role) {
  const admin = role === "ADMIN";
  const identity = {
    accountId: admin
      ? "00000000-0000-4000-8000-000000000002"
      : "00000000-0000-4000-8000-000000000001",
    displayName: admin ? "示例管理员" : "示例学生",
    email: admin ? "admin@example.test" : "student@example.test",
    accessLevel: role,
    role,
    teacherQualificationStatus: admin ? "APPROVED" : "NONE",
    accountStatus: "ENABLED",
    revision: 1,
    session: {
      issuedAt: "2026-12-07T02:00:00Z",
      absoluteExpiresAt: "2027-01-06T02:00:00Z",
      idleExpiresAt: "2026-12-14T02:00:00Z",
    },
  };
  const csrfToken = "mock-entry-token";
  let signedIn = false;

  await page.route("**/api/v1/account/entry-context", (route) =>
    route.fulfill({
      json: {
        csrfToken,
        expiresAt: new Date(Date.now() + 30 * 60 * 1000).toISOString(),
        limits: { passwordMinLength: 12, passwordMaxLength: 256, displayNameMaxLength: 64 },
      },
    }),
  );
  await page.route("**/api/v1/account/session", async (route) => {
    const req = route.request();
    if (req.method() === "POST") {
      if (req.headers()["x-csrf-token"] !== csrfToken) {
        return route.fulfill({
          status: 403,
          json: { code: "CSRF_INVALID", message: "Entry context is missing or invalid." },
        });
      }
      if (req.postDataJSON()?.email !== identity.email) {
        return route.fulfill({
          status: 401,
          json: { code: "INVALID_CREDENTIALS", message: "Invalid credentials." },
        });
      }
      signedIn = true;
    } else if (req.method() === "DELETE") {
      signedIn = false;
      return route.fulfill({ status: 204 });
    } else if (req.method() !== "GET") {
      return route.fallback();
    }
    return signedIn
      ? route.fulfill({ json: identity })
      : route.fulfill({
          status: 401,
          json: { code: "AUTHENTICATION_REQUIRED", message: "Sign-in required." },
        });
  });

  return identity;
}
