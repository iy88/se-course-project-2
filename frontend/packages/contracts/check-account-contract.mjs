import assert from "node:assert/strict";
import { readFileSync } from "node:fs";

const contract = JSON.parse(
  readFileSync(
    new URL("../../../backend/backend-app/src/main/resources/static/openapi.json", import.meta.url),
    "utf8",
  ),
);

for (const [action, id, success, response] of [
  ["status", "inspectInvitation", 200, "InvitationStatusResponse"],
  ["resend", "resendInvitation", 202, "InvitationResendResponse"],
]) {
  const operation = contract.paths[`/account/invitations/${action}`].post;
  assert.equal(operation.operationId, id);
  assert.equal(operation["x-implementation-status"], "implemented");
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
