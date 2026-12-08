import { MOCK_ENTRY_TOKEN } from "./admin-server.mjs";

export const INVITEE = "new.admin@example.test";
export const ADMIN_TOKEN = "A".repeat(43);
export const TEACHER_TOKEN = "T".repeat(43);
const ACTIVATE = "/account/invitations/activate";
const RESEND = "/account/email-verifications";

export function createInvitationFlow() {
  let currentToken = ADMIN_TOKEN;
  let counter = 0;
  let limit;
  const requests = [];

  return {
    requests,
    get currentToken() {
      return currentToken;
    },
    rateLimitNext(seconds) {
      limit = seconds;
    },
    handle(request, state) {
      if (request.method !== "POST" || ![ACTIVATE, RESEND].includes(request.path)) return;
      requests.push(request);
      if (request.headers["x-csrf-token"] !== MOCK_ENTRY_TOKEN) {
        return { status: 403, json: { code: "CSRF_INVALID" } };
      }
      if (request.path === RESEND) {
        if (limit !== undefined) {
          const seconds = limit;
          limit = undefined;
          return {
            status: 429,
            headers: { "Retry-After": String(seconds) },
            json: { code: "EMAIL_VERIFICATION_RATE_LIMITED" },
          };
        }
        if (request.body.email === INVITEE && request.body.purpose === "INVITE_ADMIN") {
          counter += 1;
          currentToken = String(counter).padStart(43, "R");
        }
        return { status: 202, json: { resendAfterSeconds: 30 } };
      }
      const { token, inviteRole, displayName } = request.body;
      if (!currentToken || token !== currentToken || inviteRole !== "ADMIN") {
        return { status: 422, json: { code: "EMAIL_VERIFICATION_INVALID" } };
      }
      currentToken = undefined;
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
    },
  };
}
