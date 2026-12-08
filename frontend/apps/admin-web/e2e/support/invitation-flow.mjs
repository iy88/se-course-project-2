import { MOCK_ENTRY_TOKEN } from "./admin-server.mjs";

export const INVITEE = "new.admin@example.test";
export const ADMIN_TOKEN = "A".repeat(43);
export const TEACHER_TOKEN = "T".repeat(43);
const STATUS = "/account/invitations/status";
const ACTIVATE = "/account/invitations/activate";
const RESEND = "/account/invitations/resend";

export function createInvitationFlow() {
  let currentToken = ADMIN_TOKEN;
  let tokenStatus = "ACTIVE";
  let counter = 0;
  let limit;
  const requests = [];
  const statusRequests = [];

  function statusResponse(request) {
    statusRequests.push(request);
    if (request.body.token === TEACHER_TOKEN) {
      return { status: 200, json: { status: "ACTIVE", inviteRole: "TEACHER" } };
    }
    if (!currentToken || tokenStatus === "INVALID" || request.body.token !== currentToken) {
      return { status: 200, json: { status: "INVALID", inviteRole: null } };
    }
    return { status: 200, json: { status: tokenStatus, inviteRole: "ADMIN" } };
  }

  function resendResponse(request) {
    if (limit !== undefined) {
      const seconds = limit;
      limit = undefined;
      return {
        status: 429,
        headers: { "Retry-After": String(seconds) },
        json: { code: "EMAIL_VERIFICATION_RATE_LIMITED" },
      };
    }
    if (!currentToken || tokenStatus !== "EXPIRED" || request.body.token !== currentToken) {
      return { status: 422, json: { code: "EMAIL_VERIFICATION_INVALID" } };
    }
    if (request.body.email !== INVITEE) {
      return { status: 422, json: { code: "EMAIL_VERIFICATION_INVALID" } };
    }
    counter += 1;
    currentToken = String(counter).padStart(43, "R");
    tokenStatus = "ACTIVE";
    return { status: 202, json: { resendAfterSeconds: 30 } };
  }

  function activationResponse(request, state) {
    const { token, inviteRole, displayName } = request.body;
    if (
      !currentToken ||
      tokenStatus !== "ACTIVE" ||
      token !== currentToken ||
      inviteRole !== "ADMIN"
    ) {
      return { status: 422, json: { code: "EMAIL_VERIFICATION_INVALID" } };
    }
    currentToken = undefined;
    tokenStatus = "INVALID";
    const account = {
      accountId: "99999999-9999-4999-8999-999999999999",
      email: INVITEE,
      displayName,
      role: "ADMIN",
      teacherQualificationStatus: "APPROVED",
      accessLevel: "ADMIN",
      accountStatus: "ENABLED",
      revision: 1,
      createdAt: "2026-12-08T00:00:00Z",
    };
    state.accounts.push({ ...account, updatedAt: account.createdAt });
    return { status: 201, json: account };
  }

  return {
    requests,
    statusRequests,
    get currentToken() {
      return currentToken;
    },
    expire() {
      tokenStatus = "EXPIRED";
    },
    invalidate() {
      tokenStatus = "INVALID";
    },
    rateLimitNext(seconds) {
      limit = seconds;
    },
    handle(request, state) {
      if (request.method !== "POST") return;
      if (request.headers["x-csrf-token"] !== MOCK_ENTRY_TOKEN) {
        return { status: 403, json: { code: "CSRF_INVALID" } };
      }
      if (request.path === STATUS) return statusResponse(request);
      if (![ACTIVATE, RESEND].includes(request.path)) return;
      requests.push(request);
      return request.path === RESEND ? resendResponse(request) : activationResponse(request, state);
    },
  };
}
