// Shared response helpers for the admin-web double. The account, model usage and feedback modules
// all answer with the same envelope so an injected failure looks like the published contract.

export function now() {
  return "2026-12-07T02:00:00Z";
}

export function ok(status, body, headers) {
  return { status, json: body, headers };
}

export function failure(status, code, message, extra = {}, headers = {}) {
  return { status, json: { code, message, ...extra }, headers };
}

export function isFailure(value) {
  return typeof value.status === "number" && value.json !== undefined;
}

export function paginate(rows, query) {
  const page = Math.max(1, Number(query.page ?? 1));
  const size = Math.max(1, Number(query.size ?? 20));
  const start = (page - 1) * size;
  return { items: rows.slice(start, start + size), page, size, total: rows.length };
}

export function sessionAccount(state) {
  return state.session
    ? state.accounts.find((account) => account.accountId === state.session.accountId)
    : undefined;
}

/** Returns the signed-in administrator, or the contract failure that refuses the request. */
export function requireAdmin(state) {
  const account = sessionAccount(state);
  if (!account) return failure(401, "AUTHENTICATION_REQUIRED", "需要登录。");
  if (account.role !== "ADMIN") return failure(403, "FORBIDDEN", "当前身份没有该操作权限。");
  return account;
}
