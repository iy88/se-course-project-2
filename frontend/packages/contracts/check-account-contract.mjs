import assert from "node:assert/strict";
import { readFileSync } from "node:fs";

const contract = JSON.parse(
  readFileSync(
    new URL("../../../backend/backend-app/src/main/resources/static/openapi.json", import.meta.url),
    "utf8",
  ),
);

for (const operation of Object.values(contract.paths).flatMap(Object.values)) {
  if (!operation["x-iteration"]) {
    assert.equal(operation["x-implementation-status"], "implemented", operation.operationId);
  }
}

for (const [action, id, success, response] of [
  ["status", "inspectInvitation", 200, "InvitationStatusResponse"],
  ["resend", "resendInvitation", 202, "InvitationResendResponse"],
]) {
  const operation = contract.paths[`/account/invitations/${action}`].post;
  assert.equal(operation.operationId, id);
  assert.ok(operation.security.some((requirement) => Object.hasOwn(requirement, "entry")));
  assert.ok(operation.parameters.some(({ $ref }) => $ref === "#/components/parameters/CsrfToken"));
  assert.equal(
    operation.responses[success].content["application/json"].schema.$ref,
    `#/components/schemas/${response}`,
  );
  for (const [status, name] of [
    [422, "InvalidInput"],
    [429, "RateLimited"],
    [503, "Unavailable"],
  ]) {
    assert.equal(operation.responses[status].$ref, `#/components/responses/${name}`);
  }
}

const invitations = contract.paths["/admin/accounts/teachers"].get;
assert.equal(invitations.operationId, "listTeacherInvitations");
assert.ok(invitations.parameters.some(({ name }) => name === "invitationStatus"));
assert.equal(
  invitations.responses[200].content["application/json"].schema.$ref,
  "#/components/schemas/TeacherInvitationViewPage",
);
assert.deepEqual(contract.components.schemas.TeacherInvitationStatus.enum, [
  "PENDING",
  "ACCEPTED",
  "CANCELLED",
  "EXPIRED",
]);

const passwordReset = contract.components.schemas.ResetPasswordRequest;
assert.deepEqual(passwordReset.required, ["code", "newPassword"]);
assert.deepEqual(passwordReset.oneOf, [
  {
    required: ["verificationId"],
    properties: { verificationId: { type: "string", format: "uuid" }, email: false },
  },
  {
    required: ["email"],
    properties: { email: { type: "string", format: "email" }, verificationId: false },
  },
]);

const quotaPath = contract.paths["/account/llm-quota"];
assert.deepEqual(Object.keys(quotaPath), ["get"]);
const quota = quotaPath.get;
assert.equal(quota.operationId, "getMyLlmQuota");
assert.deepEqual(quota.security, [{ session: [] }]);
assert.equal(quota.parameters, undefined);
assert.equal(quota.requestBody, undefined);
assert.equal(quota.responses[200].headers["Cache-Control"].$ref, "#/components/headers/NoStore");
assert.equal(
  quota.responses[200].content["application/json"].schema.$ref,
  "#/components/schemas/MyLlmQuotaView",
);
for (const [status, name] of [
  [401, "Unauthorized"],
  [403, "Forbidden"],
  [404, "NotFound"],
  [503, "Unavailable"],
]) {
  assert.equal(quota.responses[status].$ref, `#/components/responses/${name}`);
}
assert.deepEqual(contract.components.schemas.QuotaWindowState.enum, [
  "UNSTARTED",
  "ACTIVE",
  "EXHAUSTED",
]);
assert.deepEqual(contract.components.schemas.QuotaWindow.required, [
  "limit",
  "settledCost",
  "remainingCost",
  "windowStartedAt",
  "windowEndsAt",
  "quotaWindowState",
]);
const { MyLlmQuotaView, AdminExemptUsageView, ExemptUsageWindow } = contract.components.schemas;
assert.deepEqual(MyLlmQuotaView.oneOf, [
  { $ref: "#/components/schemas/MeteredLlmQuotaView" },
  { $ref: "#/components/schemas/AdminExemptUsageView" },
]);
assert.deepEqual(AdminExemptUsageView.properties.quotaMode.enum, ["ADMIN_EXEMPT"]);
assert.deepEqual(AdminExemptUsageView.properties.costUnit.enum, ["CREDIT"]);
assert.deepEqual(AdminExemptUsageView.required, [
  "accountId",
  "quotaMode",
  "costUnit",
  "observedAt",
  "sevenDay",
  "fiveHour",
]);
assert.equal(
  AdminExemptUsageView.properties.fiveHour.$ref,
  "#/components/schemas/ExemptUsageWindow",
);
assert.equal(
  AdminExemptUsageView.properties.sevenDay.$ref,
  "#/components/schemas/ExemptUsageWindow",
);
assert.deepEqual(ExemptUsageWindow.required, ["knownCost", "callCount", "missingCostCount"]);
assert.deepEqual(contract.components.schemas.MeteredLlmQuotaView.required, [
  "accountId",
  "quotaMode",
  "costUnit",
  "sevenDay",
  "fiveHour",
]);
assert.deepEqual(contract.components.schemas.MeteredLlmQuotaView.properties.quotaMode.enum, [
  "STUDENT_OR_TEACHER",
]);
assert.deepEqual(contract.components.schemas.MeteredLlmQuotaView.properties.costUnit.enum, [
  "CREDIT",
]);
const llmQuotaPaths = Object.keys(contract.paths).filter((path) => path.includes("llm-quota"));
assert.ok(llmQuotaPaths.includes("/account/llm-quota"));
for (const path of llmQuotaPaths.filter((path) => path !== "/account/llm-quota")) {
  for (const operation of Object.values(contract.paths[path])) {
    assert.equal(operation["x-iteration"], "I03", path);
  }
}
