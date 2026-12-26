import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import * as fx from "./test/i03-fixtures.mjs";
import {
  parseQaPath,
  parseQaRouteSearch,
  qaAttachmentOpenHref,
  qaCitationOpenHref,
  qaCreateSessionRequest,
  qaEntryHref,
  qaSessionHref,
} from "./src/qa-navigation.ts";
import { parseQaCitationOrdinals, resolveQaCitationOrdinals } from "./src/qa-citations.ts";
import { quotaResetFingerprintInput } from "./src/quota-contracts.ts";

const read = (path) => JSON.parse(readFileSync(new URL(path, import.meta.url), "utf8"));
const uuidPattern = /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/iu;
const spec = read("../../../backend/backend-app/src/main/resources/static/openapi.json");
const designFixtures = read(
  "../../../docs/design/implementation-plan/iteration-03/contract-fixtures.json",
);
const exampleSpec = read(
  "../../../backend/backend-app/src/test/resources/contracts/examples.openapi.json",
);
const schemas = spec.components.schemas;

function resolve(shape) {
  let current = shape;
  const seen = new Set();
  while (current && current.$ref) {
    if (seen.has(current.$ref)) throw new Error("Circular schema reference: " + current.$ref);
    seen.add(current.$ref);
    const parts = current.$ref.split("/").slice(1);
    let target = spec;
    for (const part of parts) {
      target = target?.[part.replace(/~1/gu, "/").replace(/~0/gu, "~")];
    }
    if (!target) throw new Error("Missing schema reference: " + current.$ref);
    current = target;
  }
  return current;
}

function numeric(shape, value) {
  if (typeof value !== "number" || !Number.isFinite(value)) return false;
  if (shape.minimum !== undefined && value < shape.minimum) return false;
  if (shape.maximum !== undefined && value > shape.maximum) return false;
  if (shape.exclusiveMinimum !== undefined && value <= shape.exclusiveMinimum) return false;
  if (shape.exclusiveMaximum !== undefined && value >= shape.exclusiveMaximum) return false;
  if (shape.multipleOf !== undefined) {
    const ratio = value / shape.multipleOf;
    if (Math.abs(ratio - Math.round(ratio)) > 1e-9) return false;
  }
  return true;
}

function matches(shape, value) {
  if (shape === true || shape === undefined) return true;
  if (shape === false) return false;
  const resolved = resolve(shape);
  let valid = true;
  if (resolved.oneOf) {
    valid =
      valid && resolved.oneOf.filter((alternative) => matches(alternative, value)).length === 1;
  }
  if (resolved.anyOf) {
    valid = valid && resolved.anyOf.some((alternative) => matches(alternative, value));
  }
  if (resolved.allOf) {
    valid = valid && resolved.allOf.every((alternative) => matches(alternative, value));
  }
  if (Object.hasOwn(resolved, "const") && !Object.is(resolved.const, value)) valid = false;
  if (resolved.enum && !resolved.enum.some((item) => Object.is(item, value))) valid = false;
  if (!valid) return false;
  const type = resolved.type ?? (resolved.properties || resolved.required ? "object" : undefined);
  switch (type) {
    case "object": {
      if (value === null || typeof value !== "object" || Array.isArray(value)) return false;
      if (!(resolved.required ?? []).every((key) => Object.hasOwn(value, key))) return false;
      return Object.entries(value).every(([key, item]) => {
        if (Object.hasOwn(resolved.properties ?? {}, key)) {
          return matches(resolved.properties[key], item);
        }
        if (resolved.additionalProperties === false) return false;
        if (resolved.additionalProperties !== undefined && resolved.additionalProperties !== true) {
          return matches(resolved.additionalProperties, item);
        }
        return true;
      });
    }
    case "array": {
      if (!Array.isArray(value)) return false;
      if (resolved.minItems !== undefined && value.length < resolved.minItems) return false;
      if (resolved.maxItems !== undefined && value.length > resolved.maxItems) return false;
      if (resolved.uniqueItems) {
        const keys = value.map((item) => JSON.stringify(item));
        if (new Set(keys).size !== keys.length) return false;
      }
      return resolved.items === undefined || value.every((item) => matches(resolved.items, item));
    }
    case "integer":
      return Number.isSafeInteger(value) && numeric(resolved, value);
    case "number":
      return numeric(resolved, value);
    case "string": {
      if (typeof value !== "string") return false;
      const length = [...value].length;
      if (resolved.minLength !== undefined && length < resolved.minLength) return false;
      if (resolved.maxLength !== undefined && length > resolved.maxLength) return false;
      if (resolved.pattern && !new RegExp(resolved.pattern, "u").test(value)) return false;
      if (resolved.format === "uuid") {
        if (!/^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/iu.test(value)) return false;
      } else if (resolved.format === "date-time") {
        if (
          !/^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d+)?(?:Z|[+-]\d{2}:\d{2})$/u.test(value) ||
          Number.isNaN(Date.parse(value))
        ) {
          return false;
        }
      } else if (resolved.format === "uri") {
        try {
          new URL(value);
        } catch {
          return false;
        }
      }
      return true;
    }
    case "boolean":
      return typeof value === "boolean";
    case "null":
      return value === null;
    case undefined:
      return true;
    default:
      throw new Error("Unsupported fixture schema: " + JSON.stringify(shape));
  }
}

function assertMatches(name, shape, value) {
  assert.ok(matches(shape, value), name + " should match the contract schema");
}

function assertRejects(name, shape, value) {
  assert.equal(matches(shape, value), false, name + " must be rejected by the contract schema");
}

function operationParam(operation, name) {
  for (const parameter of operation.parameters ?? []) {
    const resolved = parameter.$ref
      ? spec.components.parameters[parameter.$ref.split("/").at(-1)]
      : parameter;
    if (resolved.name === name) return resolved;
  }
  return undefined;
}

function designCase(id) {
  const item = designFixtures.cases.find((entry) => entry.id === id);
  assert.ok(item, "design fixture " + id + " is missing");
  return item;
}

// ---- Operation inventory and freeze metadata ----
const newOperations = [
  ["QA-14", "get", "/qa/capabilities", "getQaCapabilities", 200, "QaCapabilities"],
  ["QA-01", "post", "/qa/sessions", "createQaSession", 201, "SessionSnapshot"],
  [
    "QA-02",
    "post",
    "/qa/sessions/{sessionId}/generations",
    "acceptQaGeneration",
    202,
    "GenerationAccepted",
  ],
  ["QA-03", "get", "/qa/sessions/{sessionId}/events", "streamQaSessionEvents", 200, null],
  ["QA-04", "get", "/qa/sessions", "listQaSessions", 200, "QaSessionPage"],
  ["QA-05", "get", "/qa/sessions/{sessionId}", "getQaSession", 200, "SessionSnapshot"],
  [
    "QA-06",
    "put",
    "/qa/sessions/{sessionId}/active-answer",
    "activateQaAnswer",
    200,
    "SessionSnapshot",
  ],
  ["QA-07", "delete", "/qa/sessions/{sessionId}", "deleteQaSession", 204, null],
  [
    "QA-08",
    "get",
    "/qa/sessions/{sessionId}/answers/{answerVersionId}/citations/{citationId}/open",
    "openQaCitation",
    302,
    null,
  ],
  [
    "QA-10",
    "post",
    "/qa/sessions/{sessionId}/attachments/uploads",
    "beginQaAttachmentUpload",
    201,
    "QaAttachmentUploadTicket",
  ],
  [
    "QA-11",
    "post",
    "/qa/sessions/{sessionId}/attachments/uploads/{uploadId}/confirm",
    "confirmQaAttachmentUpload",
    200,
    "AttachmentView",
  ],
  [
    "QA-12",
    "get",
    "/qa/sessions/{sessionId}/attachments/{attachmentId}/open",
    "openQaAttachment",
    302,
    null,
  ],
  [
    "QA-13",
    "delete",
    "/qa/sessions/{sessionId}/messages/{messageId}",
    "deleteQaUserMessage",
    200,
    "SessionSnapshot",
  ],
  [
    "A-29",
    "get",
    "/admin/accounts/{accountId}/llm-quota",
    "getAdminAccountLlmQuota",
    200,
    "AccountQuotaDetail",
  ],
  ["A-30", "get", "/admin/llm-quota-policy", "getLlmQuotaPolicy", 200, "LLMQuotaPolicyView"],
  [
    "A-31",
    "put",
    "/admin/llm-quota-policy",
    "updateLlmQuotaPolicy",
    200,
    "LLMQuotaPolicyUpdateResult",
  ],
  ["A-32", "post", "/admin/llm-quota-resets", "resetLlmQuota", 200, "LLMQuotaResetReceipt"],
];

for (const [id, method, path, operationId, status, schemaName] of newOperations) {
  const operation = spec.paths[path]?.[method];
  assert.ok(operation, id + " operation is missing");
  assert.equal(operation.operationId, operationId);
  assert.ok(operation.summary?.startsWith(id + " "), id + " summary must identify the contract");
  assert.equal(operation["x-iteration"], "I03", id + " must be tagged I03");
  assert.equal(operation["x-implementation-status"], "implemented", id + " must be implemented");
  assert.deepEqual(operation.security, [{ session: [] }], id + " must require a session");
  const response = operation.responses[String(status)];
  assert.ok(response, id + " is missing success status " + status);
  if (status === 302) {
    assert.equal(response.content, undefined);
    assert.equal(response.headers.Location.required, true);
    assert.equal(response.headers["Cache-Control"].schema.const, "private, no-store");
  } else if (status === 204) {
    assert.equal(response.content, undefined);
  } else if (id === "QA-03") {
    assert.ok(response.content["text/event-stream"]);
    assert.equal(response["x-sse-event-schema"], "QaSseEvent");
    assert.equal(response.headers["Cache-Control"].schema.const, "no-store");
  } else {
    assert.equal(
      response.content["application/json"].schema.$ref,
      "#/components/schemas/" + schemaName,
    );
    assert.ok(response.headers["Cache-Control"], id + " success response must be no-store");
  }
  if (["post", "put", "delete"].includes(method)) {
    assert.ok(operationParam(operation, "Origin"), id + " needs Origin");
    assert.ok(operationParam(operation, "X-CSRF-Token"), id + " needs CSRF");
  }
}

for (const [path, method] of [
  ["/admin/llm-quota-policy", "put"],
  ["/admin/llm-quota-resets", "post"],
]) {
  assert.equal(operationParam(spec.paths[path][method], "Idempotency-Key")?.required, true);
}
for (const [path, method, status] of [
  ["/qa/sessions/{sessionId}/generations", "post", "409"],
  ["/qa/sessions/{sessionId}/generations", "post", "422"],
  ["/qa/sessions/{sessionId}/generations", "post", "429"],
  ["/qa/sessions/{sessionId}/attachments/{attachmentId}/open", "get", "410"],
  ["/qa/sessions/{sessionId}/messages/{messageId}", "delete", "409"],
  ["/qa/sessions/{sessionId}/messages/{messageId}", "delete", "422"],
]) {
  assert.ok(spec.paths[path][method].responses[status], path + " missing " + status);
}
assert.equal(
  spec.paths["/qa/sessions/{sessionId}/attachments/{attachmentId}/open"].get.responses["410"].$ref,
  "#/components/responses/AttachmentExpired",
);
const deleteSession = spec.paths["/qa/sessions/{sessionId}"].delete.responses["204"];
assert.equal(deleteSession.headers["X-Recovery-Operation-Id"].required, true);
assert.deepEqual(deleteSession.headers["X-Recovery-Confirmation"].schema.enum, [
  "CONFIRMED",
  "PENDING",
]);
assert.equal(
  Object.keys(spec.paths).some((path) => path.startsWith("/qa/") && path.includes("feedback")),
  false,
  "QA-09 is an application-internal port, not an HTTP route",
);
assert.ok(schemas.ReadOnlyEvidence, "QA-09 wire projection must be registered");

const i03Operations = Object.values(spec.paths)
  .flatMap((methods) => Object.values(methods))
  .filter((operation) => operation["x-iteration"] === "I03");
assert.equal(i03Operations.length, newOperations.length);
for (const [id, method, path] of newOperations) {
  const operation = spec.paths[path][method];
  assert.ok(i03Operations.includes(operation), id + " must be included in the I03 inventory");
}

// ---- A-13 / A-14 extensions ----
const adminAccounts = spec.paths["/admin/accounts"].get;
assert.equal(
  operationParam(adminAccounts, "quotaState").schema.$ref,
  "#/components/schemas/AdminQuotaState",
);
assert.equal(operationParam(adminAccounts, "hasActiveQuotaWindow").schema.type, "boolean");
assert.equal(operationParam(adminAccounts, "accountId"), undefined);
assert.match("accountId,asc", new RegExp(operationParam(adminAccounts, "sort").schema.pattern));
assert.equal(
  operationParam(spec.paths["/admin/accounts/{accountId}"].get, "accountId").schema.format,
  "uuid",
);
assert.ok(operationParam(adminAccounts, "sort").description.includes("sevenDayUsed"));
assert.ok(operationParam(adminAccounts, "sort").description.includes("fiveHourUsed"));
assert.deepEqual(schemas.AdminQuotaState.enum, [
  "UNSTARTED",
  "ACTIVE",
  "FIVE_HOUR_EXHAUSTED",
  "SEVEN_DAY_EXHAUSTED",
  "BOTH_EXHAUSTED",
  "DEBT",
  "EXEMPT",
]);
assert.equal(schemas.AdminAccountView.required.includes("quotaSummary"), true);
assert.equal(
  schemas.AdminAccountView.properties.quotaSummary.$ref,
  "#/components/schemas/AdminAccountQuotaSummary",
);
assert.equal(schemas.AdminAccountView.properties.quotaSummary.anyOf, undefined);
assert.ok(operationParam(spec.paths["/admin/accounts"].get, "size"));
assert.equal(schemas.BudgetMode.enum.includes("ADMIN_EXEMPT"), true);

// ---- Design fixtures ----
assertMatches("design QA-ASK request", schemas.GenerationRequest, designCase("QA-ASK").request);
assert.deepEqual(schemas.QaGenerationOptionsRequest.default, {
  queryRewriteEnabled: false,
  thinkingLevel: "MEDIUM",
});
assert.equal(designCase("QA-OPTIONS-DEFAULT").expect.effective.thinkingLevel, "MEDIUM");
assert.equal(designCase("QA-OPTIONS-HISTORY").generationOptions.effective.thinkingLevel, "MEDIUM");
for (const id of ["QA-OPTIONS-ASK", "QA-OPTIONS-DEFAULT"]) {
  const item = designCase(id);
  assertMatches("design " + id + " request", schemas.GenerationRequest, item.request);
  assertMatches("design " + id + " options view", schemas.QaGenerationOptionsView, {
    requested: item.expect.requested,
    effective: item.expect.effective,
    version: item.expect.version,
  });
}
assertMatches(
  "design QA-OPTIONS-HISTORY options view",
  schemas.QaGenerationOptionsView,
  designCase("QA-OPTIONS-HISTORY").generationOptions,
);
assertMatches(
  "design QA-OPTIONS-HISTORY capabilities",
  schemas.QaGenerationCapabilities,
  designCase("QA-OPTIONS-HISTORY").generationOptionsCapabilities,
);
for (const request of designCase("QA-OPTIONS-MUTATIONS").requests) {
  assertMatches("design QA-OPTIONS-MUTATIONS request", schemas.GenerationRequest, request);
}
assertMatches(
  "design QA-EXPIRED attachment",
  schemas.AttachmentView,
  designCase("QA-EXPIRED").attachment,
);
const designContext = designCase("QA-CONTEXT");
assertMatches("design QA-CONTEXT usage", schemas.ContextUsage, designContext.contextUsage);
assert.equal(
  (designContext.contextUsage.usedInputTokens / designContext.contextUsage.contextLimitTokens) *
    100,
  designContext.expect.usedPercent,
);
const windowUsage = designContext.contextUsage;
assert.equal(windowUsage.nonThinkingInputLimitTokens, 991808);
assert.equal(windowUsage.effectiveInputLimitTokens, 983616);
assert.equal(
  windowUsage.remainingInputTokens,
  windowUsage.effectiveInputLimitTokens - windowUsage.usedInputTokens,
);
assert.equal(windowUsage.contextLimitTokens - windowUsage.nonThinkingInputLimitTokens, 8192);
assert.equal(windowUsage.contextLimitTokens - windowUsage.effectiveInputLimitTokens - 10, 16374);
// D2: every design stream event uses the frozen two-channel raw delta contract.
const designStream = designCase("QA-STREAM");
assert.ok(designStream.events.some((event) => event.event === "sources"));
assert.ok(designStream.events.some((event) => event.event === "completed"));
for (const event of designStream.events) {
  assertMatches("design QA-STREAM " + event.event + " #" + event.id, schemas.QaSseEvent, event);
}
for (const event of designStream.events.filter((candidate) => candidate.event === "delta")) {
  assert.deepEqual(Object.keys(event.data).sort(), ["answerVersionId", "channel", "textAppend"]);
  assert.ok(typeof event.data.textAppend === "string" && event.data.textAppend.length > 0);
}
// Independent rejection samples for the replaced legacy wire format.
const legacyPartDelta = {
  id: "42",
  event: "delta",
  data: {
    answerVersionId: fx.ids.answer,
    partId: fx.ids.part,
    kind: "GENERAL",
    markdownAppend: "旧版分段增量",
    citationIds: [fx.ids.citation],
  },
};
assertRejects("legacy part delta", schemas.QaSseEvent, legacyPartDelta);
assertRejects("legacy fields mixed with new delta", schemas.QaSseEvent, {
  id: "42",
  event: "delta",
  data: {
    answerVersionId: fx.ids.answer,
    channel: "CONTENT",
    textAppend: "新字段混用旧字段",
    partId: fx.ids.part,
    markdownAppend: "旧版分段增量",
  },
});
for (const patch of [
  { answerVersionId: null },
  { channel: null },
  { textAppend: null },
  { textAppend: "" },
  { unknown: null },
]) {
  assertRejects("malformed delta " + JSON.stringify(patch), schemas.QaSseDeltaData, {
    answerVersionId: fx.ids.answer,
    channel: "CONTENT",
    textAppend: "正文",
    ...patch,
  });
}
assertRejects("legacy usage-less failed terminal", schemas.QaSseEvent, {
  id: "45",
  event: "failed",
  data: {
    answerVersionId: fx.ids.answer,
    state: "FAILED",
    historyRevision: "2",
    finalCitations: [],
    code: "MODEL_FAILURE",
    message: "生成失败",
    retryable: true,
  },
});

for (const id of ["QA-STREAM", "QA-EMPTY-THINKING", "QA-DUAL-CHANNEL", "QA-CROSS-FRAME-CITE"]) {
  const entry = designCase(id);
  assert.ok(Array.isArray(entry.events) && entry.events.length > 0, id + " events missing");
  for (const event of entry.events) {
    assertMatches("design " + id + " " + event.event + " #" + event.id, schemas.QaSseEvent, event);
    if (event.event === "delta") {
      assert.deepEqual(Object.keys(event.data).sort(), [
        "answerVersionId",
        "channel",
        "textAppend",
      ]);
      assert.ok(typeof event.data.textAppend === "string" && event.data.textAppend.length > 0);
    }
  }
}
for (const id of ["QA-STREAM", "QA-EMPTY-THINKING", "QA-DUAL-CHANNEL", "QA-FAILURE-REPLAY"]) {
  const message = designCase(id).message;
  assertMatches("design " + id + " message", schemas.QaAssistantMessage, message);
  assert.ok(Object.hasOwn(message, "thinking"), id + " thinking must be present");
  assert.ok(message.thinking === null || typeof message.thinking === "string");
  assert.equal(typeof message.content, "string");
  assert.equal(Object.hasOwn(message, "parts"), false);
}
const multiTurnDesign = designCase("QA-MULTITURN");
assertMatches(
  "design QA-MULTITURN previous message",
  schemas.QaAssistantMessage,
  multiTurnDesign.previousMessage,
);
const failureDesign = designCase("QA-FAILURE-REPLAY");
assertMatches("design QA-FAILURE-REPLAY terminal", schemas.QaSseEvent, failureDesign.terminal);
assertMatches("design QA-FAILURE-REPLAY replay", schemas.QaSseEvent, failureDesign.replay);
assert.deepEqual(failureDesign.replay, failureDesign.terminal);
for (const id of ["QA-CROSS-FRAME-CITE", "QA-SPARSE-ORDINAL"]) {
  for (const citation of designCase(id).finalCitations) {
    assertMatches("design " + id + " final citation", schemas.CitationView, citation);
  }
}
for (const citation of designCase("QA-SPARSE-ORDINAL").sourceSummaries) {
  assertMatches("design QA-SPARSE-ORDINAL source summary", schemas.CitationView, citation);
}

// D7 design examples: SELECTED/ALL requests, receipts, stale/legacy errors and read view.
const selectedDesign = designCase("A-32-SELECTED");
const staleDesign = designCase("A-32-SELECTED-STALE");
const legacyRejectDesign = designCase("A-32-LEGACY-REJECT");
const allDesign = designCase("A-32-ALL");
const readViewDesign = designCase("A-32-READ-VIEW");
assertMatches("design A-32-SELECTED request", schemas.LLMQuotaResetRequest, selectedDesign.request);
assertMatches(
  "design A-32-SELECTED-STALE request",
  schemas.LLMQuotaResetRequest,
  staleDesign.request,
);
assertRejects(
  "design A-32-LEGACY-REJECT request",
  schemas.LLMQuotaResetRequest,
  legacyRejectDesign.request,
);
assertMatches("design A-32-ALL request", schemas.LLMQuotaResetRequest, allDesign.request);
assertMatches(
  "design A-32-SELECTED receipt",
  schemas.LLMQuotaResetReceipt,
  selectedDesign.expect.body,
);
assertMatches("design A-32-ALL receipt", schemas.LLMQuotaResetReceipt, allDesign.expect.body);
assert.equal(allDesign.expect.body.affectedAccounts, null);
assert.equal(
  selectedDesign.expect.body.globalResetEpoch,
  selectedDesign.request.expectedGlobalResetEpoch,
);
assert.equal(
  selectedDesign.expect.body.affectedAccounts,
  selectedDesign.request.selectedAccounts.length,
);
assert.equal(staleDesign.expect.status, 409);
assert.equal(staleDesign.expect.code, "ACCOUNT_SELECTION_STALE");
assert.equal(legacyRejectDesign.expect.status, 422);
assert.equal(legacyRejectDesign.expect.code, "INPUT_INVALID");
const readViewByAccount = new Map(readViewDesign.accounts.map((entry) => [entry.accountId, entry]));
assert.equal(readViewByAccount.size, readViewDesign.accounts.length);
for (const account of readViewDesign.accounts) {
  assert.deepEqual(Object.keys(account).sort(), [
    "accountId",
    "accountResetEpoch",
    "globalResetEpoch",
    "policyRevision",
  ]);
  assert.ok(uuidPattern.test(account.accountId));
  for (const field of ["policyRevision", "globalResetEpoch", "accountResetEpoch"]) {
    assert.ok(Number.isSafeInteger(account[field]) && account[field] >= 1);
  }
  assert.equal(account.policyRevision, selectedDesign.request.expectedPolicyRevision);
  assert.equal(account.globalResetEpoch, selectedDesign.request.expectedGlobalResetEpoch);
}
for (const selected of selectedDesign.request.selectedAccounts) {
  const baseline = readViewByAccount.get(selected.accountId);
  assert.ok(baseline, "selected account missing from D7 read view");
  assert.equal(selected.expectedAccountResetEpoch, baseline.accountResetEpoch);
  assert.equal(
    selectedDesign.expect.body.accountResetEpochs[selected.accountId],
    selected.expectedAccountResetEpoch + 1,
  );
}
assertMatches(
  "design A-31-SUCCESS body",
  schemas.LLMQuotaPolicyUpdateResult,
  designCase("A-31-SUCCESS").expect.body,
);
assert.deepEqual(designCase("A-31-SUCCESS").expect.body, fx.policyUpdateResult);

// ---- QA positives ----
for (const request of [
  { origin: "DIRECT" },
  { origin: "COURSE", courseId: fx.ids.course },
  { origin: "SECTION", courseId: fx.ids.course, sectionId: fx.ids.section },
  { origin: "MATERIAL", materialVersionId: fx.ids.materialVersion, courseId: fx.ids.course },
]) {
  assertMatches("QA-01 request", schemas.QaCreateSessionRequest, request);
}
for (const request of [
  fx.askRequest,
  {
    requestId: fx.ids.request,
    operation: "ASK",
    attachmentIds: [fx.ids.attachment],
    base: { tailAnswerVersionId: fx.ids.answer, historyRevision: "2" },
  },
  {
    requestId: fx.ids.request,
    operation: "EDIT",
    targetMessageId: fx.ids.question,
    text: "修改问题",
    attachmentIds: [],
  },
  {
    requestId: fx.ids.request,
    operation: "REGENERATE",
    targetMessageId: fx.ids.answer,
  },
  fx.askRequestWithOptions,
  fx.editRequestWithOptions,
  fx.regenerateRequestWithOptions,
]) {
  assertMatches("QA-02 request", schemas.GenerationRequest, request);
}
for (const value of [fx.sessionPage, fx.generationAccepted, fx.generationAcceptedWithSnapshot]) {
  assertMatches("QA session/generation response", schemas.QaSessionPage, fx.sessionPage);
  assert.ok(value);
}
assertMatches("QA-02 accepted", schemas.GenerationAccepted, fx.generationAccepted);
assertMatches(
  "QA-02 accepted with options",
  schemas.GenerationAccepted,
  fx.generationAcceptedWithOptions,
);
assertMatches(
  "QA-02 accepted snapshot",
  schemas.GenerationAccepted,
  fx.generationAcceptedWithSnapshot,
);
assert.ok(schemas.GenerationAccepted.required.includes("generationOptions"));
assert.equal(
  schemas.GenerationAccepted.properties.generationOptions.$ref,
  "#/components/schemas/QaGenerationOptionsView",
);
assert.equal(schemas.GenerationAccepted.properties.generationOptions.anyOf, undefined);
assertMatches("QA-05 snapshot", schemas.SessionSnapshot, fx.snapshot);
assert.ok(schemas.SessionSnapshot.required.includes("generationOptionsCapabilities"));
assert.equal(
  schemas.SessionSnapshot.properties.generationOptionsCapabilities.$ref,
  "#/components/schemas/QaGenerationCapabilities",
);
assert.equal(schemas.SessionSnapshot.properties.generationOptionsCapabilities.anyOf, undefined);
assertMatches(
  "QA-05 assistant options view",
  schemas.QaGenerationOptionsView,
  fx.snapshot.messages[1].generationOptions,
);
assertMatches(
  "QA-05 capabilities",
  schemas.QaGenerationCapabilities,
  fx.snapshot.generationOptionsCapabilities,
);
assertMatches("QA-14 composer settings", schemas.QaCapabilities, {
  configVersion: "a".repeat(64),
  generationOptionsCapabilities: fx.snapshot.generationOptionsCapabilities,
  attachmentLimits: { maxCount: 20, maxBytes: 104857600 },
});
assertRejects("QA-14 missing config version", schemas.QaCapabilities, {
  generationOptionsCapabilities: fx.snapshot.generationOptionsCapabilities,
  attachmentLimits: { maxCount: 20, maxBytes: 104857600 },
});
assertRejects("QA-14 invalid attachment limits", schemas.QaCapabilities, {
  configVersion: "a".repeat(64),
  generationOptionsCapabilities: fx.snapshot.generationOptionsCapabilities,
  attachmentLimits: { maxCount: 0, maxBytes: 104857600 },
});
assertMatches(
  "QA-13 snapshot recovery projection",
  schemas.SessionSnapshot,
  fx.snapshotWithRecovery,
);
assertMatches("QA-06 activate", schemas.QaActivateAnswerRequest, fx.activateAnswerRequest);
assertMatches("QA-10 upload request", schemas.QaAttachmentUploadRequest, fx.uploadRequest);
assertMatches("QA-10 upload ticket", schemas.QaAttachmentUploadTicket, fx.uploadTicket);
assertMatches("QA-11 attachment", schemas.AttachmentView, fx.attachmentView);
assertMatches("QA-09 evidence", schemas.ReadOnlyEvidence, fx.readOnlyEvidence);

// ---- QA negatives ----
assertRejects("QA-01 DIRECT with courseId", schemas.QaCreateSessionRequest, {
  origin: "DIRECT",
  courseId: fx.ids.course,
});
assertRejects("QA-01 SECTION missing sectionId", schemas.QaCreateSessionRequest, {
  origin: "SECTION",
  courseId: fx.ids.course,
});
assertRejects("QA-01 COURSE with sectionId", schemas.QaCreateSessionRequest, {
  origin: "COURSE",
  courseId: fx.ids.course,
  sectionId: fx.ids.section,
});
assertRejects("QA-01 MATERIAL missing version", schemas.QaCreateSessionRequest, {
  origin: "MATERIAL",
});
assert.throws(
  () => qaCreateSessionRequest({ materialVersionId: fx.ids.materialVersion }),
  TypeError,
);
assertRejects("QA-01 material requires course", schemas.QaCreateSessionRequest, {
  origin: "MATERIAL",
  materialVersionId: fx.ids.materialVersion,
});
assertRejects("QA-01 material section requires course", schemas.QaCreateSessionRequest, {
  origin: "MATERIAL",
  sectionId: fx.ids.section,
  materialVersionId: fx.ids.materialVersion,
});
assertRejects("QA-01 invalid origin", schemas.QaCreateSessionRequest, { origin: "WEB" });
assertRejects("QA-01 invalid UUID", schemas.QaCreateSessionRequest, {
  origin: "COURSE",
  courseId: "not-a-uuid",
});
assertRejects("QA-02 ASK without text/attachments", schemas.GenerationRequest, {
  requestId: fx.ids.request,
  operation: "ASK",
  base: { tailAnswerVersionId: null, historyRevision: "0" },
});
assertRejects("QA-02 ASK empty text", schemas.GenerationRequest, {
  ...fx.askRequest,
  text: "",
});
assertRejects("QA-02 ASK empty attachments", schemas.GenerationRequest, {
  requestId: fx.ids.request,
  operation: "ASK",
  attachmentIds: [],
  base: { tailAnswerVersionId: null, historyRevision: "0" },
});
assertRejects("QA-02 EDIT missing target", schemas.GenerationRequest, {
  requestId: fx.ids.request,
  operation: "EDIT",
  text: "修改",
});
assertRejects("QA-02 EDIT empty text", schemas.GenerationRequest, {
  requestId: fx.ids.request,
  operation: "EDIT",
  targetMessageId: fx.ids.question,
  text: "",
});
assertRejects("QA-02 REGENERATE with text", schemas.GenerationRequest, {
  requestId: fx.ids.request,
  operation: "REGENERATE",
  targetMessageId: fx.ids.answer,
  text: "不允许",
});
assertRejects("QA-02 invalid operation", schemas.GenerationRequest, {
  requestId: fx.ids.request,
  operation: "STOP",
});
assertRejects("QA-02 options unknown field", schemas.GenerationRequest, {
  ...fx.askRequestWithOptions,
  options: { ...fx.askRequestWithOptions.options, model: "other" },
});
assertRejects("QA-02 options non-boolean rewrite", schemas.GenerationRequest, {
  ...fx.askRequestWithOptions,
  options: { queryRewriteEnabled: "yes", thinkingLevel: "OFF" },
});
assertRejects("QA-02 options unknown level", schemas.GenerationRequest, {
  ...fx.askRequestWithOptions,
  options: { queryRewriteEnabled: false, thinkingLevel: "MAX" },
});
assertRejects("QA-05 invalid effective thinking level", schemas.QaGenerationOptionsView, {
  ...fx.generationOptions,
  effective: { queryRewriteEnabled: true, thinkingLevel: "DEFAULT" },
});
assertRejects("QA-02 rejects provider-default thinking", schemas.GenerationRequest, {
  ...fx.askRequestWithOptions,
  options: { ...fx.askRequestWithOptions.options, thinkingLevel: "PROVIDER_DEFAULT" },
});
assertRejects("QA-05 rejects provider-default thinking", schemas.QaGenerationOptionsView, {
  ...fx.generationOptionsDefault,
  effective: { queryRewriteEnabled: false, thinkingLevel: "PROVIDER_DEFAULT" },
});
assertRejects(
  "QA capabilities reject provider-default thinking",
  schemas.QaGenerationCapabilities,
  {
    ...fx.generationCapabilities,
    defaultThinkingLevel: "PROVIDER_DEFAULT",
  },
);
assertRejects("QA-05 rejects v1 generation options", schemas.QaGenerationOptionsView, {
  ...fx.generationOptions,
  version: "qa-generation-options-v1",
});
assertRejects("QA capabilities reject v1 policy versions", schemas.QaGenerationCapabilities, {
  ...fx.generationCapabilities,
  optionsVersion: "qa-generation-options-v1:example-model:prompt-1:example-profile",
});
assertMatches(
  "QA options accept a model-qualified v2 policy version",
  schemas.QaGenerationOptionsView,
  {
    ...fx.generationOptions,
    version: "qa-generation-options-v2:example-model:prompt-1:example-profile",
  },
);
assertRejects("QA-05 options missing version", schemas.QaGenerationOptionsView, {
  requested: fx.generationOptions.requested,
  effective: fx.generationOptions.effective,
});
assertRejects("QA-05 capabilities missing supported levels", schemas.QaGenerationCapabilities, {
  queryRewriteEnabledSupported: true,
  queryRewriteEnabledDefault: false,
  defaultThinkingLevel: "MEDIUM",
  optionsVersion: "qa-generation-options-v2",
});
assertMatches(
  "QA-05 default options view with null requested level",
  schemas.QaGenerationOptionsView,
  fx.generationOptionsDefault,
);
assertRejects(
  "QA-05 assistant missing generationOptions",
  schemas.QaAssistantMessage,
  (() => {
    const copy = structuredClone(fx.snapshot.messages[1]);
    delete copy.generationOptions;
    return copy;
  })(),
);
assertRejects("QA-05 assistant null generationOptions", schemas.QaAssistantMessage, {
  ...fx.snapshot.messages[1],
  generationOptions: null,
});
assertRejects(
  "QA snapshot missing generationOptionsCapabilities",
  schemas.SessionSnapshot,
  (() => {
    const copy = structuredClone(fx.snapshot);
    delete copy.generationOptionsCapabilities;
    return copy;
  })(),
);
assertRejects("QA snapshot null generationOptionsCapabilities", schemas.SessionSnapshot, {
  ...fx.snapshot,
  generationOptionsCapabilities: null,
});
assertRejects(
  "QA snapshot assistant missing generationOptions",
  schemas.SessionSnapshot,
  (() => {
    const copy = structuredClone(fx.snapshot);
    delete copy.messages[1].generationOptions;
    return copy;
  })(),
);
assertRejects("QA snapshot assistant null generationOptions", schemas.SessionSnapshot, {
  ...fx.snapshot,
  messages: [fx.snapshot.messages[0], { ...fx.snapshot.messages[1], generationOptions: null }],
});
assertRejects(
  "QA accepted missing generationOptions",
  schemas.GenerationAccepted,
  (() => {
    const copy = structuredClone(fx.generationAccepted);
    delete copy.generationOptions;
    return copy;
  })(),
);
assertRejects("QA accepted null generationOptions", schemas.GenerationAccepted, {
  ...fx.generationAccepted,
  generationOptions: null,
});
assertRejects("QA snapshot extra field", schemas.SessionSnapshot, {
  ...fx.snapshot,
  privateBody: "hidden",
});
assertRejects(
  "QA snapshot missing contextUsage",
  schemas.SessionSnapshot,
  (() => {
    const copy = structuredClone(fx.snapshot);
    delete copy.contextUsage;
    return copy;
  })(),
);
assertRejects("QA snapshot invalid revision", schemas.SessionSnapshot, {
  ...fx.snapshot,
  historyRevision: "01",
});
assertRejects("QA snapshot numeric revision", schemas.SessionSnapshot, {
  ...fx.snapshot,
  historyRevision: 2,
});
assertRejects("QA snapshot invalid message role", schemas.SessionSnapshot, {
  ...fx.snapshot,
  messages: [{ ...fx.snapshot.messages[1], role: "USER" }],
});
assertRejects("QA snapshot invalid availability", schemas.SessionSnapshot, {
  ...fx.snapshot,
  sourceSummaries: [{ ...fx.citationView, availability: "GONE" }],
});
assertRejects("QA snapshot negative usage", schemas.SessionSnapshot, {
  ...fx.snapshot,
  messages: [
    fx.snapshot.messages[0],
    {
      ...fx.snapshot.messages[1],
      queryTokenUsage: { ...fx.knownUsage, inputTokens: -1 },
    },
  ],
});
assertRejects("QA snapshot missing effective input limit", schemas.SessionSnapshot, {
  ...fx.snapshot,
  contextUsage: (() => {
    const copy = structuredClone(fx.contextUsage);
    delete copy.effectiveInputLimitTokens;
    return copy;
  })(),
});
assertRejects("QA snapshot bad attachment size", schemas.SessionSnapshot, {
  ...fx.snapshot,
  messages: [
    {
      ...fx.snapshot.messages[0],
      attachments: [{ ...fx.attachmentView, sizeBytes: 0 }],
    },
    fx.snapshot.messages[1],
  ],
});
assertRejects("QA snapshot invalid sibling index", schemas.SessionSnapshot, {
  ...fx.snapshot,
  siblings: [{ ...fx.snapshot.siblings[0], selectedIndex: -1 }],
});
assertRejects("QA snapshot bad recovery state", schemas.SessionSnapshot, {
  ...fx.snapshot,
  recoveryConfirmation: "MAYBE",
});
assertRejects("QA accepted invalid sync", schemas.GenerationAccepted, {
  ...fx.generationAccepted,
  sync: "STALE",
});
assertRejects("QA accepted invalid stream URL", schemas.GenerationAccepted, {
  ...fx.generationAccepted,
  streamUrl: "/events",
});
assertRejects("QA-04 page bad size", schemas.QaSessionPage, { ...fx.sessionPage, size: 101 });
assertRejects("QA-04 title over 60", schemas.QaSessionPage, {
  ...fx.sessionPage,
  items: [{ ...fx.sessionPage.items[0], title: "a".repeat(61) }],
});
assertMatches("QA-04 title 60", schemas.QaSessionPage, {
  ...fx.sessionPage,
  items: [{ ...fx.sessionPage.items[0], title: "a".repeat(60) }],
});
assertRejects("QA-06 missing expected revision", schemas.QaActivateAnswerRequest, {
  answerVersionId: fx.ids.answer,
});
assertRejects("QA-10 zero size", schemas.QaAttachmentUploadRequest, {
  ...fx.uploadRequest,
  fileSpec: { ...fx.uploadRequest.fileSpec, sizeBytes: 0 },
});
assertRejects("QA-10 missing checksum", schemas.QaAttachmentUploadRequest, {
  ...fx.uploadRequest,
  fileSpec: { mediaType: "application/pdf", sizeBytes: 1, checksumAlgorithm: "SHA256" },
});
assertRejects("QA-10 bad ticket URL", schemas.QaAttachmentUploadTicket, {
  ...fx.uploadTicket,
  putUrl: "not-a-url",
});
assertRejects("QA-10 ticket missing headers", schemas.QaAttachmentUploadTicket, {
  uploadId: fx.ids.upload,
  putUrl: fx.uploadTicket.putUrl,
  uploadExpiresAt: fx.uploadTicket.uploadExpiresAt,
});

// ---- SSE positives and negatives ----
for (const [name, event] of Object.entries(fx.sseEvents)) {
  assertMatches("SSE " + name, schemas.QaSseEvent, event);
}
assertRejects("SSE closed with id", schemas.QaSseEvent, {
  id: "46",
  event: "subscription_closed",
  data: {},
});
assertRejects("SSE closed private data", schemas.QaSseEvent, {
  event: "subscription_closed",
  data: { answer: "private" },
});
assertRejects("SSE failed with completed state", schemas.QaSseEvent, {
  ...fx.sseEvents.failed,
  data: { ...fx.sseEvents.failed.data, state: "COMPLETED" },
});
assertRejects("SSE delta old part shape", schemas.QaSseEvent, {
  ...fx.sseEvents.delta,
  data: {
    answerVersionId: fx.ids.answer,
    partId: fx.ids.part,
    kind: "GENERAL",
    markdownAppend: "x",
    citationIds: [],
  },
});
assertRejects("SSE delta missing textAppend", schemas.QaSseEvent, {
  ...fx.sseEvents.delta,
  data: { answerVersionId: fx.ids.answer, channel: "CONTENT" },
});
assertRejects("SSE delta invalid channel", schemas.QaSseEvent, {
  ...fx.sseEvents.delta,
  data: { answerVersionId: fx.ids.answer, channel: "NOTICE", textAppend: "x" },
});
assertRejects("SSE sources missing basis", schemas.QaSseEvent, {
  ...fx.sseEvents.sources,
  data: {
    answerVersionId: fx.ids.answer,
    addedVersionIds: [],
    removedVersionIds: [],
    sourceSummaries: [],
  },
});
assertRejects("SSE completed FAILED state", schemas.QaSseEvent, {
  ...fx.sseEvents.completed,
  data: { ...fx.sseEvents.completed.data, state: "FAILED" },
});
assertRejects("SSE usage missing projection", schemas.QaSseEvent, {
  id: "44",
  event: "query_usage_updated",
  data: { answerVersionId: fx.ids.answer },
});
assertRejects("SSE session deleted without id", schemas.QaSseEvent, {
  event: "session_deleted",
  data: {},
});
assertRejects("SSE non-decimal id", schemas.QaSseEvent, {
  ...fx.sseEvents.delta,
  id: "042",
});
assertRejects("SSE unknown event", schemas.QaSseEvent, {
  id: "41",
  event: "unknown",
  data: {},
});

// ---- Quota positives ----
assertMatches("A-13 account with quota summary", schemas.AdminAccountView, fx.adminAccount);
assertMatches("A-29 detail", schemas.AccountQuotaDetail, fx.accountQuotaDetail);
assertMatches("A-29 detail exempt unstarted", schemas.AccountQuotaDetail, {
  ...fx.accountQuotaDetail,
  quotaMode: "ADMIN_EXEMPT",
  exemptUsage: {
    observedAt: "2026-12-24T10:00:00Z",
    fiveHour: { knownCost: 0, callCount: 0, missingCostCount: 0 },
    sevenDay: { knownCost: 4.5, callCount: 3, missingCostCount: 1 },
  },
  sevenDay: fx.unstartedQuotaWindow,
  fiveHour: fx.unstartedQuotaWindow,
  debtCost: 0,
  lastConsumedAt: null,
  recentResets: [],
});
assertMatches("A-30 policy", schemas.LLMQuotaPolicyView, fx.quotaPolicy);
assertMatches("A-30 bootstrap policy with null updater", schemas.LLMQuotaPolicyView, {
  ...fx.quotaPolicy,
  updatedBy: null,
  source: "BOOTSTRAP_ENV",
});
assertMatches("A-29 recent reset record", schemas.LLMQuotaRecentReset, fx.recentReset);
assertMatches("A-31 request", schemas.LLMQuotaPolicyUpdateRequest, fx.policyUpdateRequest);
assertMatches("A-31 result", schemas.LLMQuotaPolicyUpdateResult, fx.policyUpdateResult);
assertMatches("A-32 selected", schemas.LLMQuotaResetRequest, fx.resetSelectedRequest);
assertMatches("A-32 all", schemas.LLMQuotaResetRequest, fx.resetAllRequest);
assertMatches("A-32 selected receipt", schemas.LLMQuotaResetReceipt, fx.resetReceiptSelected);
assertMatches("A-32 all receipt", schemas.LLMQuotaResetReceipt, fx.resetReceiptAll);

// ---- Quota negatives ----
assertRejects("A-30 zero limit", schemas.LLMQuotaPolicyView, {
  ...fx.quotaPolicy,
  sevenDayCostLimit: 0,
});
assertRejects("A-30 negative limit", schemas.LLMQuotaPolicyView, {
  ...fx.quotaPolicy,
  fiveHourCostLimit: -1,
});
assertRejects("A-30 token unit", schemas.LLMQuotaPolicyView, {
  ...fx.quotaPolicy,
  costUnit: "TOKEN",
});
assertRejects("A-30 empty pricing version", schemas.LLMQuotaPolicyView, {
  ...fx.quotaPolicy,
  pricingVersion: "",
});
assertRejects("A-29 recent reset must not be command receipt", schemas.AccountQuotaDetail, {
  ...fx.accountQuotaDetail,
  recentResets: [fx.resetReceiptSelected],
});
assertRejects(
  "A-29 admin window uses quotaWindowState",
  schemas.AdminQuotaWindow,
  (() => {
    const copy = { ...fx.adminQuotaWindow, state: "ACTIVE" };
    delete copy.quotaWindowState;
    return copy;
  })(),
);
assertRejects("A-29 recent reset scope enum", schemas.LLMQuotaRecentReset, {
  ...fx.recentReset,
  scope: "GLOBAL",
});
assertRejects("A-30 missing updater", schemas.LLMQuotaPolicyView, {
  ...fx.quotaPolicy,
  updatedBy: { accountId: fx.ids.admin },
});
assert.equal(schemas.LLMQuotaPolicyView.properties.pricingVersion.readOnly, true);
assertRejects("A-31 cannot set pricing version", schemas.LLMQuotaPolicyUpdateRequest, {
  ...fx.policyUpdateRequest,
  pricingVersion: fx.quotaPolicy.pricingVersion,
});
assertRejects("A-31 zero limit request", schemas.LLMQuotaPolicyUpdateRequest, {
  ...fx.policyUpdateRequest,
  fiveHourCostLimit: 0,
});
assertRejects("A-31 empty reason", schemas.LLMQuotaPolicyUpdateRequest, {
  ...fx.policyUpdateRequest,
  reason: "",
});
assertRejects("A-31 revision zero", schemas.LLMQuotaPolicyUpdateRequest, {
  ...fx.policyUpdateRequest,
  expectedRevision: 0,
});
assertRejects("A-31 result epoch mismatch shape", schemas.LLMQuotaPolicyUpdateResult, {
  ...fx.policyUpdateResult,
  policy: { ...fx.quotaPolicy, revision: 0 },
});
assertRejects("A-32 selected empty", schemas.LLMQuotaResetRequest, {
  ...fx.resetSelectedRequest,
  selectedAccounts: [],
});
assertRejects("A-32 selected duplicate", schemas.LLMQuotaResetRequest, {
  ...fx.resetSelectedRequest,
  selectedAccounts: [
    { accountId: fx.ids.student, expectedAccountResetEpoch: 2 },
    { accountId: fx.ids.student, expectedAccountResetEpoch: 2 },
  ],
});
assertRejects("A-32 selected over 100", schemas.LLMQuotaResetRequest, {
  ...fx.resetSelectedRequest,
  selectedAccounts: Array.from({ length: 101 }, (_, index) => ({
    accountId: "00000000-0000-4000-8000-" + String(index + 1).padStart(12, "0"),
    expectedAccountResetEpoch: 0,
  })),
});
assertRejects("A-32 selected with confirmation", schemas.LLMQuotaResetRequest, {
  ...fx.resetSelectedRequest,
  confirmation: "RESET_ALL_USERS",
});
assertRejects("A-32 all missing confirmation", schemas.LLMQuotaResetRequest, {
  scope: "ALL",
  expectedPolicyRevision: 8,
  reason: "全量重置",
});
assertRejects("A-32 all wrong confirmation", schemas.LLMQuotaResetRequest, {
  ...fx.resetAllRequest,
  confirmation: "yes",
});
assertRejects("A-32 receipt missing effectiveAt", schemas.LLMQuotaResetReceipt, {
  resetId: fx.ids.reset,
  scope: "ALL",
  affectedAccounts: null,
  globalResetEpoch: 5,
});
assertRejects("A-29 negative window cost", schemas.AccountQuotaDetail, {
  ...fx.accountQuotaDetail,
  sevenDay: { ...fx.adminQuotaWindow, reservedCost: -1 },
});
assertRejects("A-29 invalid quota mode", schemas.AccountQuotaDetail, {
  ...fx.accountQuotaDetail,
  quotaMode: "EXEMPT",
});
assertRejects("A-29 negative debt", schemas.AccountQuotaDetail, {
  ...fx.accountQuotaDetail,
  debtCost: -1,
});
assertRejects("A-29 missing raw usage field", schemas.AccountQuotaDetail, {
  ...fx.accountQuotaDetail,
  rawUsage: (() => {
    const copy = structuredClone(fx.rawUsage);
    delete copy.attempts;
    return copy;
  })(),
});
assertRejects("A-13 invalid quota state summary", schemas.AdminAccountView, {
  ...fx.adminAccount,
  quotaSummary: { ...fx.adminAccount.quotaSummary, quotaState: "BROKEN" },
});
assertRejects(
  "A-13 missing quota summary",
  schemas.AdminAccountView,
  (() => {
    const copy = structuredClone(fx.adminAccount);
    delete copy.quotaSummary;
    return copy;
  })(),
);
assertRejects("A-13 null quota summary", schemas.AdminAccountView, {
  ...fx.adminAccount,
  quotaSummary: null,
});
assertRejects("A-13 negative window summary", schemas.AdminAccountView, {
  ...fx.adminAccount,
  quotaSummary: {
    ...fx.adminAccount.quotaSummary,
    sevenDay: { ...fx.adminQuotaWindow, settledCost: -1 },
  },
});

// ---- Feedback and statistics extensions ----
assertMatches("FB-01 answer feedback", schemas.SubmitFeedbackRequest, fx.feedbackAnswer);
assertMatches("FB-01 citation feedback", schemas.SubmitFeedbackRequest, fx.feedbackCitation);
assertRejects("FB-01 mismatched answer type", schemas.SubmitFeedbackRequest, {
  ...fx.feedbackAnswer,
  type: "citation_issue",
});
assertRejects("FB-01 answer with material visit", schemas.SubmitFeedbackRequest, {
  ...fx.feedbackAnswer,
  materialOpenVisitId: fx.ids.request,
});
assertRejects("FB-01 empty answer description", schemas.SubmitFeedbackRequest, {
  ...fx.feedbackAnswer,
  description: "",
});
assertRejects("FB-01 overlong citation description", schemas.SubmitFeedbackRequest, {
  ...fx.feedbackCitation,
  description: "a".repeat(2001),
});
assertMatches(
  "FB-03 handler detail with QA evidence",
  schemas.FeedbackDetail,
  fx.handlerFeedbackDetail,
);
for (const name of ["FeedbackListItem", "StudentFeedbackDetail", "HandlerFeedbackDetail"]) {
  assert.ok(schemas[name].properties.targetType.enum.includes("answer"));
  assert.ok(schemas[name].properties.targetType.enum.includes("citation"));
}
assert.ok(schemas.FeedbackDetail.oneOf[2].properties.targetType.enum.includes("citation"));
assertMatches("ST-07 QA model attempt", schemas.ModelCallAttempt, fx.modelCallAttempt);
assertMatches(
  "ST-06 summary",
  spec.paths["/admin/llm-calls/summary"].get.responses["200"].content["application/json"].schema,
  fx.modelSummary,
);
assertMatches("ST-06 daily", schemas.AdminModelDailyUsage, fx.modelDailyUsage);
assertMatches("ST-05 learning statistics", schemas.AdminLearningStatistics, fx.learningStatistics);
assert.deepEqual(schemas.ModelCallPurpose.enum, [
  "SEARCH_QUERY",
  "COURSE_INDEX",
  "MATERIAL_INDEX",
  "QA_PLAN",
  "QA_QUERY",
  "QA_RERANK",
  "QA_GENERATION",
  "QA_TITLE",
]);
assertRejects("ST-07 invalid purpose", schemas.ModelCallAttempt, {
  ...fx.modelCallAttempt,
  purpose: "QA_UNKNOWN",
});
const attemptWithoutSentAt = { ...fx.modelCallAttempt };
delete attemptWithoutSentAt.sentAt;
assertRejects("ST-07 attempt missing sentAt key", schemas.ModelCallAttempt, attemptWithoutSentAt);
assertRejects("ST-07 negative cache use", schemas.ModelCallAttempt, {
  ...fx.modelCallAttempt,
  cacheHitInputTokens: -1,
});
assertRejects("ST-05 negative question count", schemas.AdminLearningStatistics, {
  ...fx.learningStatistics,
  questionCount: -1,
});
assertRejects("ST-06 negative unsent count", schemas.AdminModelDailyUsage, {
  ...fx.modelDailyUsage,
  authorizedUnsentCount: -1,
});

// ---- Shared routes and props ----
assert.equal(qaSessionHref(), "/qa");
assert.equal(qaSessionHref(fx.ids.session), "/qa/" + fx.ids.session);
assert.throws(() => qaSessionHref("//other.invalid"), TypeError);
assert.deepEqual(parseQaPath("/qa"), { sessionId: null });
assert.deepEqual(parseQaPath("/qa/" + fx.ids.session + "/"), { sessionId: fx.ids.session });
assert.equal(parseQaPath("/qa/not-a-uuid"), undefined);
assert.equal(parseQaPath("/other"), undefined);
assert.equal(parseQaPath(undefined), undefined);
const entry = qaEntryHref({
  courseId: fx.ids.course,
  sectionId: fx.ids.section,
  materialVersionId: fx.ids.materialVersion,
});
assert.ok(entry.startsWith("/qa?"));
const search = new URL(entry, "https://test.invalid").searchParams;
assert.equal(search.get("courseId"), fx.ids.course);
assert.equal(search.get("sectionId"), fx.ids.section);
assert.equal(search.get("materialVersionId"), fx.ids.materialVersion);
assert.deepEqual(
  parseQaRouteSearch({
    courseId: fx.ids.course,
    sectionId: "bad",
    materialVersionId: fx.ids.materialVersion,
    other: fx.ids.session,
  }),
  { courseId: fx.ids.course, materialVersionId: fx.ids.materialVersion },
);
const practiceEntry = {
  courseId: fx.ids.course,
  sectionId: fx.ids.section,
  practiceVersionId: fx.ids.materialVersion,
  questionIndex: 0,
};
const practiceSearch = parseQaRouteSearch(
  Object.fromEntries(new URL(qaEntryHref(practiceEntry), "https://test.invalid").searchParams),
);
assert.deepEqual(practiceSearch, practiceEntry);
assert.deepEqual(qaCreateSessionRequest(practiceSearch), { origin: "PRACTICE", ...practiceEntry });
assertMatches(
  "practice entry",
  schemas.QaCreateSessionRequest,
  qaCreateSessionRequest(practiceSearch),
);
assert.throws(() => qaCreateSessionRequest({ ...practiceEntry, questionIndex: -1 }));
assert.throws(() =>
  qaCreateSessionRequest({ ...practiceEntry, materialVersionId: fx.ids.materialVersion }),
);
const sectionMaterial = qaCreateSessionRequest({
  courseId: fx.ids.course,
  sectionId: fx.ids.section,
  materialVersionId: fx.ids.materialVersion,
});
assert.deepEqual(sectionMaterial, {
  origin: "MATERIAL",
  courseId: fx.ids.course,
  sectionId: fx.ids.section,
  materialVersionId: fx.ids.materialVersion,
});
assertMatches("route section material", schemas.QaCreateSessionRequest, sectionMaterial);
assertMatches("route direct request", schemas.QaCreateSessionRequest, qaCreateSessionRequest({}));
assertMatches(
  "route course request",
  schemas.QaCreateSessionRequest,
  qaCreateSessionRequest({ courseId: fx.ids.course }),
);
assertMatches(
  "route section request",
  schemas.QaCreateSessionRequest,
  qaCreateSessionRequest({ courseId: fx.ids.course, sectionId: fx.ids.section }),
);
assertMatches(
  "route material request",
  schemas.QaCreateSessionRequest,
  qaCreateSessionRequest({
    materialVersionId: fx.ids.materialVersion,
    courseId: fx.ids.course,
  }),
);
assert.equal(
  qaCitationOpenHref(
    {
      sessionId: fx.ids.session,
      answerVersionId: fx.ids.answer,
      citationId: fx.ids.citation,
    },
    fx.ids.request,
  ),
  "/api/v1/qa/sessions/" +
    fx.ids.session +
    "/answers/" +
    fx.ids.answer +
    "/citations/" +
    fx.ids.citation +
    "/open?visitId=" +
    fx.ids.request,
);
assert.equal(
  qaCitationOpenHref({
    sessionId: fx.ids.session,
    answerVersionId: fx.ids.answer,
    citationId: fx.ids.citation,
  }),
  "/api/v1/qa/sessions/" +
    fx.ids.session +
    "/answers/" +
    fx.ids.answer +
    "/citations/" +
    fx.ids.citation +
    "/open",
);
assert.equal(
  qaAttachmentOpenHref({ sessionId: fx.ids.session, attachmentId: fx.ids.attachment }),
  "/api/v1/qa/sessions/" + fx.ids.session + "/attachments/" + fx.ids.attachment + "/open",
);
assert.throws(
  () =>
    qaCitationOpenHref(
      { sessionId: "//evil", answerVersionId: fx.ids.answer, citationId: fx.ids.citation },
      fx.ids.request,
    ),
  TypeError,
);

// ---- D2 raw answer contract and two-channel stream ----
const assistantShape = schemas.QaAssistantMessage;
assert.ok(assistantShape.properties.thinking, "assistant thinking must be declared");
assert.ok(assistantShape.properties.content, "assistant content must be declared");
assert.equal(assistantShape.properties.parts, undefined, "assistant parts must be removed");
assert.ok(assistantShape.required.includes("thinking"), "thinking is required (nullable)");
assert.ok(assistantShape.required.includes("content"), "content is required string");
assert.ok(
  assistantShape.required.includes("generationOptions"),
  "generationOptions is required on assistant messages",
);
assert.equal(
  assistantShape.properties.generationOptions.$ref,
  "#/components/schemas/QaGenerationOptionsView",
);
assert.equal(assistantShape.properties.generationOptions.anyOf, undefined);
assert.deepEqual(assistantShape.properties.thinking.anyOf, [{ type: "string" }, { type: "null" }]);
assert.equal(assistantShape.properties.content.type, "string");
assert.equal(schemas.QaPartKind, undefined);
assert.equal(schemas.QaPartView, undefined);
assert.deepEqual(schemas.QaSseDeltaChannel.enum, ["THINKING", "CONTENT"]);
assert.deepEqual([...schemas.QaSseDeltaData.required].sort(), [
  "answerVersionId",
  "channel",
  "textAppend",
]);
assert.equal(schemas.QaSseDeltaData.additionalProperties, false);
assert.equal(schemas.QaSseDeltaData.properties.markdownAppend, undefined);
assert.equal(schemas.QaSseDeltaData.properties.partId, undefined);
assert.equal(schemas.QaSseDeltaData.properties.citationIds, undefined);
assert.equal(schemas.QaSseDeltaData.properties.textAppend.type, "string");

assertMatches("empty thinking snapshot", schemas.SessionSnapshot, fx.emptyThinkingSnapshot);
assert.equal(fx.emptyThinkingSnapshot.messages[1].thinking, null);
assertRejects(
  "assistant missing thinking",
  schemas.QaAssistantMessage,
  (() => {
    const copy = structuredClone(fx.snapshot.messages[1]);
    delete copy.thinking;
    return copy;
  })(),
);
assertRejects(
  "assistant missing content",
  schemas.QaAssistantMessage,
  (() => {
    const copy = structuredClone(fx.snapshot.messages[1]);
    delete copy.content;
    return copy;
  })(),
);
assertRejects("assistant legacy parts field", schemas.QaAssistantMessage, {
  ...fx.snapshot.messages[1],
  parts: [],
});
const assistantWithoutOptions = { ...fx.snapshot.messages[1] };
delete assistantWithoutOptions.generationOptions;
assertRejects(
  "assistant missing generationOptions",
  schemas.QaAssistantMessage,
  assistantWithoutOptions,
);
assertRejects("assistant numeric content", schemas.QaAssistantMessage, {
  ...fx.snapshot.messages[1],
  content: 1,
});

for (const event of fx.dualChannelStream.events) {
  assertMatches("dual channel " + event.event + " " + event.id, schemas.QaSseEvent, event);
}
const dualDeltas = fx.dualChannelStream.events.filter((event) => event.event === "delta");
assert.equal(fx.dualChannelStream.events[0].event, "sources");
assert.equal(fx.dualChannelStream.events[0].id, "41");
assert.equal(fx.dualChannelStream.events[1].event, "delta");
assert.deepEqual(
  fx.dualChannelStream.events.map((event) => Number(event.id)),
  fx.dualChannelStream.events.map((_, index) => 41 + index),
);
const channelText = (channel) =>
  dualDeltas
    .filter((event) => event.data.channel === channel)
    .map((event) => event.data.textAppend)
    .join("");
assert.equal(channelText("THINKING"), fx.dualChannelStream.expect.thinking);
assert.equal(channelText("CONTENT"), fx.dualChannelStream.expect.content);
assert.deepEqual(parseQaCitationOrdinals(fx.dualChannelStream.expect.content), [2]);
assert.deepEqual(
  resolveQaCitationOrdinals(fx.dualChannelStream.expect.content, [
    fx.citationView,
    fx.citationView2,
  ]),
  [2],
);
assert.deepEqual(
  fx.dualChannelStream.events.at(-1).data.finalCitations.map((item) => item.citationId),
  [fx.ids.citation2],
);
assert.equal(fx.dualChannelStream.expect.fencedMarkerIgnored, true);

for (const event of fx.emptyThinkingStream.events) {
  assertMatches("empty thinking stream " + event.event, schemas.QaSseEvent, event);
}
assertMatches(
  "empty thinking stream snapshot",
  schemas.SessionSnapshot,
  fx.emptyThinkingStream.snapshot,
);
assert.equal(fx.emptyThinkingStream.snapshot.messages[1].thinking, null);
assert.equal(
  fx.emptyThinkingStream.events.filter(
    (event) => event.event === "delta" && event.data.channel === "THINKING",
  ).length,
  fx.emptyThinkingStream.expect.thinkingDeltaCount,
);
assert.equal(
  fx.emptyThinkingStream.events
    .filter((event) => event.event === "delta" && event.data.channel === "CONTENT")
    .map((event) => event.data.textAppend)
    .join(""),
  fx.emptyThinkingStream.expect.content,
);

// ---- Sources, citation ordinals and sparse numbering ----
const sourcesSchema = schemas.QaSseSourcesData;
assert.deepEqual([...sourcesSchema.required].sort(), [
  "addedVersionIds",
  "answerVersionId",
  "basisChanged",
  "removedVersionIds",
  "sourceSummaries",
]);
assert.equal(sourcesSchema.properties.addedVersionIds.uniqueItems, true);
assert.equal(sourcesSchema.properties.removedVersionIds.uniqueItems, true);
assert.ok(schemas.CitationView.required.includes("ordinal"), "citation ordinal is required");
assert.equal(schemas.CitationView.properties.ordinal.type, "integer");
assert.equal(schemas.CitationView.properties.ordinal.minimum, 1);
assert.equal(schemas.CitationView.properties.ordinal.nullable, undefined);
assertRejects(
  "citation missing ordinal",
  schemas.CitationView,
  (() => {
    const copy = structuredClone(fx.citationView);
    delete copy.ordinal;
    return copy;
  })(),
);
assertRejects("citation ordinal zero", schemas.CitationView, { ...fx.citationView, ordinal: 0 });
assertRejects("citation ordinal null", schemas.CitationView, { ...fx.citationView, ordinal: null });

assert.equal(fx.crossFrameCitation.frames.join(""), fx.crossFrameCitation.content);
for (const citation of fx.crossFrameCitation.sourceSummaries) {
  assertMatches("cross frame citation", schemas.CitationView, citation);
}
assert.deepEqual(
  parseQaCitationOrdinals(fx.crossFrameCitation.content),
  fx.crossFrameCitation.citedOrdinals,
);
assert.deepEqual(
  resolveQaCitationOrdinals(fx.crossFrameCitation.content, fx.crossFrameCitation.sourceSummaries),
  fx.crossFrameCitation.citedOrdinals,
);
assert.deepEqual(
  resolveQaCitationOrdinals(fx.crossFrameCitation.content, [fx.citationView, fx.citationView2]),
  [],
  "unmatched ordinals grant no citation",
);
assert.deepEqual(
  parseQaCitationOrdinals(fx.sparseCitations.content),
  fx.sparseCitations.citedOrdinals,
);
assert.deepEqual(
  resolveQaCitationOrdinals(fx.sparseCitations.content, fx.sparseCitations.sourceSummaries),
  fx.sparseCitations.citedOrdinals,
);
assert.deepEqual(
  fx.sparseCitations.finalCitations.map((item) => item.ordinal),
  [3],
  "sparse citation keeps server ordinal 3 rather than array index 1",
);
assert.equal(fx.sparseCitations.finalCitations[0].citationId, fx.ids.citation3);
for (const sample of fx.citationMarkerCases.valid) {
  assert.deepEqual(parseQaCitationOrdinals(sample.content), sample.expected, sample.name);
}
for (const sample of fx.citationMarkerCases.invalid) {
  assert.deepEqual(parseQaCitationOrdinals(sample.content), sample.expected, sample.name);
}

// ---- Terminal usage, late replacement and failed replay ----
for (const terminal of [schemas.QaSseCompletedData, schemas.QaSseFailedData]) {
  assert.ok(terminal.required.includes("queryTokenUsage"));
  assert.ok(terminal.required.includes("contextUsage"));
  assert.ok(terminal.required.includes("finalCitations"));
}
const completedMissingContext = structuredClone(fx.sseEvents.completed);
delete completedMissingContext.data.contextUsage;
assertRejects("completed missing contextUsage", schemas.QaSseEvent, completedMissingContext);
const failedMissingUsage = structuredClone(fx.sseEvents.failed);
delete failedMissingUsage.data.queryTokenUsage;
assertRejects("failed missing queryTokenUsage", schemas.QaSseEvent, failedMissingUsage);
assertRejects(
  "failed missing contextUsage",
  schemas.QaSseEvent,
  (() => {
    const copy = structuredClone(fx.sseEvents.failed);
    delete copy.data.contextUsage;
    return copy;
  })(),
);
for (const event of fx.failedReplay.events) {
  assertMatches("failed replay " + event.event + " " + event.id, schemas.QaSseEvent, event);
}
assert.equal(fx.failedReplay.events[0].event, "sources");
assert.deepEqual(
  fx.failedReplay.events.map((event) => Number(event.id)),
  fx.failedReplay.events.map((_, index) => 41 + index),
);
assertMatches("failed replay snapshot", schemas.SessionSnapshot, fx.failedReplay.snapshot);
const failedDeltas = fx.failedReplay.events.filter((event) => event.event === "delta");
assert.equal(
  failedDeltas
    .filter((event) => event.data.channel === "THINKING")
    .map((event) => event.data.textAppend)
    .join(""),
  fx.failedReplay.expect.thinking,
);
assert.equal(
  failedDeltas
    .filter((event) => event.data.channel === "CONTENT")
    .map((event) => event.data.textAppend)
    .join(""),
  fx.failedReplay.expect.content,
);
assert.equal(fx.failedReplay.snapshot.messages[1].status, "FAILED");
assert.equal(fx.failedReplay.snapshot.messages[1].thinking, fx.failedReplay.expect.thinking);
assert.equal(fx.failedReplay.snapshot.messages[1].content, fx.failedReplay.expect.content);
assert.equal(fx.failedReplay.events.at(-1).data.retryable, fx.failedReplay.expect.retryable);
assert.equal(fx.failedReplay.duplicate.id, "44");
assert.equal(fx.failedReplay.expect.duplicateIgnored, true);
assert.equal(fx.failedReplay.expect.gapRebuildsSnapshot, true);
assertMatches("late usage terminal", schemas.QaSseEvent, fx.lateUsageStream.terminal);
assertMatches("late usage replacement", schemas.QaSseEvent, fx.lateUsageStream.replacement);
assert.deepEqual([...schemas.QaSseQueryUsageUpdatedData.required].sort(), [
  "answerVersionId",
  "queryTokenUsage",
]);
assert.equal(fx.lateUsageStream.expect.fullReplacement, true);
assert.equal(fx.lateUsageStream.expect.noDoubleCount, true);

// ---- Multi-turn basis ----
assertMatches("multi-turn snapshot", schemas.SessionSnapshot, fx.multiTurnSnapshot);
assert.equal(fx.multiTurnSnapshot.messages.length, 4);
assert.equal(fx.multiTurnSnapshot.messages[1].thinking, "先核对定义。");
assert.equal(fx.multiTurnSnapshot.messages[3].content, "补充材料见第 1 条引用。\n[cite:1]");
const multiTurnSourcesEvent = {
  id: "51",
  event: "sources",
  data: {
    answerVersionId: fx.multiTurnBasis.answerVersionId,
    basisChanged: fx.multiTurnBasis.basisChanged,
    addedVersionIds: fx.multiTurnBasis.addedVersionIds,
    removedVersionIds: fx.multiTurnBasis.removedVersionIds,
    sourceSummaries: fx.multiTurnBasis.sourceSummaries,
  },
};
assertMatches("multi-turn basis sources", schemas.QaSseEvent, multiTurnSourcesEvent);
assert.deepEqual(
  fx.multiTurnBasis.modelContext.map((item) => item.content),
  ["解释低通滤波", "低通滤波保留低频。\n[cite:1]", "它和第 3 条引用有什么关系？"],
);
assert.equal(
  fx.multiTurnBasis.modelContext.some((item) => JSON.stringify(item).includes("先核对定义。")),
  false,
  "THINKING is excluded from subsequent model input",
);
for (const excluded of ["THINKING", "QA_PLAN", "NOTICE", "ATTACHMENT_BYTES"]) {
  assert.ok(fx.multiTurnBasis.excludedFromModelContext.includes(excluded));
}

// ---- Calls, objectId sources and no binary copies ----
assert.notEqual(fx.callTrace.calls[0].callId, fx.callTrace.calls[1].callId);
assert.notEqual(fx.callTrace.calls[0].callId, fx.callTrace.generationId);
assert.notEqual(fx.callTrace.calls[0].callId, fx.callTrace.streamAttemptId);
assert.notEqual(fx.callTrace.calls[1].callId, fx.callTrace.streamAttemptId);
assert.deepEqual(
  fx.callTrace.calls.map((call) => call.stage),
  ["QA_PLAN", "QA_GENERATION"],
);
for (const call of fx.callTrace.calls) {
  assert.deepEqual(
    call.orderedInputs.map((input) => input.ordinal),
    call.orderedInputs.map((_, index) => index + 1),
  );
  assert.ok(call.output?.messageId);
  assert.ok(uuidPattern.test(call.callId));
}
assert.equal(fx.callTrace.calls[1].output.messageId, fx.ids.answer);
assert.deepEqual(fx.callTrace.calls[1].output.channels, ["THINKING", "CONTENT"]);
assert.equal(fx.callTrace.calls[0].output.channel, "CONTENT");
for (const [name, ref] of Object.entries(fx.objectIdSources)) {
  assert.ok(uuidPattern.test(ref.objectId), name + " objectId must be UUID");
  assert.ok(ref.source.length > 0);
}
assert.notEqual(fx.objectIdSources.temporaryOriginal.objectId, fx.ids.part);
assert.notEqual(
  fx.objectIdSources.derivedImage.objectId,
  fx.objectIdSources.temporaryOriginal.objectId,
);
const callTraceJson = JSON.stringify(fx.callTrace);
for (const forbidden of ["objectKey", "putUrl", "signature", "data:image", "base64", "BLOB"]) {
  assert.equal(
    callTraceJson.includes(forbidden),
    false,
    "call trace must not contain " + forbidden,
  );
}
assert.equal(fx.callTrace.calls[1].orderedInputs[2].sourceRefs[0].objectId, fx.ids.materialObject);
assert.equal(
  fx.callTrace.calls[1].orderedInputs[1].sourceRefs[0].objectId,
  fx.ids.attachmentObject,
);

// ---- Feedback minimal projection ----
assertMatches("QA-09 minimal evidence", schemas.ReadOnlyEvidence, fx.readOnlyEvidence);
assert.ok(schemas.ReadOnlyEvidence.description.includes("THINKING"));
for (const field of [
  "thinking",
  "planning",
  "attachments",
  "context",
  "sources",
  "objectKey",
  "putUrl",
]) {
  assertRejects("QA-09 rejects " + field, schemas.ReadOnlyEvidence, {
    ...fx.readOnlyEvidence,
    [field]: "forbidden",
  });
}
assert.equal(fx.readOnlyEvidence.answerText.includes("先核对定义。"), false);
assert.deepEqual(fx.readOnlyEvidence.citationIds, [fx.ids.citation]);
assertRejects("FeedbackEvidence rejects thinking", schemas.FeedbackEvidence, {
  ...fx.handlerFeedbackDetail.evidence[0],
  thinking: "forbidden",
});
assertMatches("FB-03 handler detail", schemas.FeedbackDetail, fx.handlerFeedbackDetail);

// ---- A-32 D7 selection baseline, fingerprints and read views ----
assert.ok(schemas.AdminAccountQuotaSummary.required.includes("policyRevision"));
assert.ok(schemas.AdminAccountQuotaSummary.required.includes("globalResetEpoch"));
assert.ok(schemas.AdminAccountQuotaSummary.required.includes("accountResetEpoch"));
assertMatches("A-13 selection baseline summary", schemas.AdminAccountView, fx.adminAccount);
assert.equal(fx.adminAccount.quotaSummary.policyRevision, fx.accountQuotaDetail.policyRevision);
assert.equal(fx.adminAccount.quotaSummary.globalResetEpoch, fx.accountQuotaDetail.globalResetEpoch);
assert.equal(
  fx.adminAccount.quotaSummary.accountResetEpoch,
  fx.accountQuotaDetail.accountResetEpoch,
);
for (const field of ["policyRevision", "globalResetEpoch", "accountResetEpoch"]) {
  assertRejects(
    "A-13 summary missing " + field,
    schemas.AdminAccountView,
    (() => {
      const copy = structuredClone(fx.adminAccount);
      delete copy.quotaSummary[field];
      return copy;
    })(),
  );
}
assert.equal(schemas.QuotaWindowState.enum.includes("UNSTARTED"), true);
assert.deepEqual(schemas.AdminQuotaState.enum, [
  "UNSTARTED",
  "ACTIVE",
  "FIVE_HOUR_EXHAUSTED",
  "SEVEN_DAY_EXHAUSTED",
  "BOTH_EXHAUSTED",
  "DEBT",
  "EXEMPT",
]);

const selectedResetBranch = schemas.LLMQuotaResetRequest.oneOf.find(
  (branch) => branch.properties.scope?.const === "SELECTED",
);
const allResetBranch = schemas.LLMQuotaResetRequest.oneOf.find(
  (branch) => branch.properties.scope?.const === "ALL",
);
assert.ok(selectedResetBranch.required.includes("selectedAccounts"));
assert.ok(selectedResetBranch.required.includes("expectedPolicyRevision"));
assert.ok(selectedResetBranch.required.includes("expectedGlobalResetEpoch"));
assert.ok(selectedResetBranch.required.includes("reason"));
assert.equal(selectedResetBranch.properties.accountIds, undefined);
assert.equal(selectedResetBranch.properties.selectedAccounts["x-unique-by"], "accountId");
assert.ok(selectedResetBranch["x-idempotency-fingerprint"].includes("expectedGlobalResetEpoch"));
const selectedAccountShape = selectedResetBranch.properties.selectedAccounts.items;
assert.deepEqual([...selectedAccountShape.required].sort(), [
  "accountId",
  "expectedAccountResetEpoch",
]);
assert.equal(selectedAccountShape.additionalProperties, false);
assert.equal(selectedAccountShape.properties.accountId.format, "uuid");
assert.equal(selectedAccountShape.properties.expectedAccountResetEpoch.type, "integer");
assert.equal(selectedAccountShape.properties.expectedAccountResetEpoch.minimum, 0);
assert.equal(selectedResetBranch.properties.expectedPolicyRevision.minimum, 1);
assert.equal(selectedResetBranch.properties.expectedGlobalResetEpoch.minimum, 1);
assert.deepEqual([...allResetBranch.required].sort(), [
  "confirmation",
  "expectedPolicyRevision",
  "reason",
  "scope",
]);
assert.equal(allResetBranch.properties.accountIds, undefined);
assert.equal(allResetBranch.properties.selectedAccounts, undefined);
assert.equal(allResetBranch.properties.expectedGlobalResetEpoch, undefined);
assert.equal(allResetBranch.properties.confirmation.const, "RESET_ALL_USERS");

assertMatches("A-32 selected", schemas.LLMQuotaResetRequest, fx.resetSelectedRequest);
assertMatches("A-32 selected multi", schemas.LLMQuotaResetRequest, fx.resetSelectedMultiRequest);
assertMatches("A-32 all", schemas.LLMQuotaResetRequest, fx.resetAllRequest);
for (const [name, scenario] of Object.entries(fx.quotaResetScenarios)) {
  if (
    [
      "legacyAccountIds",
      "duplicateAccount",
      "missingEpoch",
      "emptySelection",
      "tooManyAccounts",
    ].includes(name)
  ) {
    assertRejects("A-32 invalid " + name, schemas.LLMQuotaResetRequest, scenario.request);
  } else {
    assertMatches("A-32 scenario " + name, schemas.LLMQuotaResetRequest, scenario.request);
  }
  assert.ok(
    ["409", "422"].includes(String(scenario.expect.status)) || scenario.expect.status === 200,
  );
}
assert.equal(fx.quotaResetScenarios.sameKeyDifferentPayload.expect.status, 409);
assert.equal(fx.quotaResetScenarios.sameKeyDifferentPayload.expect.code, "IDEMPOTENCY_CONFLICT");
assert.equal(fx.quotaResetScenarios.duplicateAccountDifferentEpoch.expect.status, 422);
assert.equal(fx.quotaResetScenarios.roleTransitionAllowed.expect.status, 200);
assertRejects("A-32 legacy accountIds", schemas.LLMQuotaResetRequest, {
  scope: "SELECTED",
  accountIds: [fx.ids.student],
  expectedPolicyRevision: 8,
  reason: "旧请求",
});
assertRejects("A-32 selected missing global epoch", schemas.LLMQuotaResetRequest, {
  ...fx.resetSelectedRequest,
  expectedGlobalResetEpoch: undefined,
});
assertRejects("A-32 ALL with selection baseline", schemas.LLMQuotaResetRequest, {
  ...fx.resetAllRequest,
  expectedGlobalResetEpoch: 4,
});
assertRejects("A-32 account entry extra field", schemas.LLMQuotaResetRequest, {
  ...fx.resetSelectedRequest,
  selectedAccounts: [{ accountId: fx.ids.student, expectedAccountResetEpoch: 2, rowVersion: 3 }],
});
assertRejects("A-32 account negative epoch", schemas.LLMQuotaResetRequest, {
  ...fx.resetSelectedRequest,
  selectedAccounts: [{ accountId: fx.ids.student, expectedAccountResetEpoch: -1 }],
});

const idleFingerprint = quotaResetFingerprintInput(fx.quotaResetFingerprint.canonical);
const reorderedFingerprint = quotaResetFingerprintInput(fx.quotaResetFingerprint.reorderedSame);
assert.deepEqual(idleFingerprint, reorderedFingerprint);
assert.deepEqual(idleFingerprint.selectedAccounts, fx.resetSelectedCanonicalAccounts);
assert.equal(fx.quotaSelectionBaseline.policyRevision, fx.quotaPolicy.revision);
assert.equal(fx.quotaSelectionBaseline.globalResetEpoch, fx.quotaPolicy.globalResetEpoch);
assert.equal(
  fx.quotaSelectionBaseline.selectedAccounts[0].expectedAccountResetEpoch,
  fx.adminAccount.quotaSummary.accountResetEpoch,
);
assert.equal(
  fx.quotaSelectionBaseline.selectedAccounts[0].expectedAccountResetEpoch,
  fx.accountQuotaDetail.accountResetEpoch,
);
assert.deepEqual(fx.quotaSelectionBaseline.selectedAccounts, fx.resetSelectedCanonicalAccounts);
for (const [name, changed] of Object.entries(fx.quotaResetFingerprint)) {
  if (["canonical", "reorderedSame"].includes(name)) continue;
  assert.notDeepEqual(quotaResetFingerprintInput(changed), idleFingerprint, name);
}
assert.notDeepEqual(
  quotaResetFingerprintInput(fx.quotaResetFingerprint.canonical),
  quotaResetFingerprintInput(fx.resetAllRequest),
);
const resetOperation = spec.paths["/admin/llm-quota-resets"].post;
assert.ok(resetOperation.description.includes("sorted"));
assert.ok(resetOperation.description.includes("QUOTA_POLICY_REVISION_CONFLICT"));
assert.ok(resetOperation.description.includes("ACCOUNT_SELECTION_STALE"));
assert.ok(resetOperation["x-error-codes"].includes("QUOTA_POLICY_REVISION_CONFLICT"));
assert.ok(resetOperation["x-error-codes"].includes("ACCOUNT_SELECTION_STALE"));
assert.equal(resetOperation.responses["409"].$ref, "#/components/responses/Conflict");
assert.equal(operationParam(resetOperation, "Idempotency-Key").required, true);
assertMatches("A-32 selected receipt", schemas.LLMQuotaResetReceipt, fx.resetReceiptSelected);
assertMatches("A-32 all receipt", schemas.LLMQuotaResetReceipt, fx.resetReceiptAll);
assertMatches("A-31 success preserved", schemas.LLMQuotaPolicyUpdateResult, fx.policyUpdateResult);
assert.deepEqual(fx.policyUpdateResult, designCase("A-31-SUCCESS").expect.body);

// ---- Errors and recovery contract ----
for (const item of fx.contractErrors) {
  assertMatches("ApiError " + item.name, schemas.ApiError, {
    code: item.code ?? "HTTP_ERROR",
    message: "错误",
    traceId: fx.ids.reset,
    details: {},
  });
  assert.ok([409, 410, 422, 429, 503].includes(item.status));
}
assertMatches("recovery snapshot pending", schemas.SessionSnapshot, {
  ...fx.snapshotWithRecovery,
  recoveryConfirmation: "PENDING",
});
assertMatches("archived snapshot", schemas.SessionSnapshot, fx.archivedSnapshot);
assert.equal(fx.archivedSnapshot.archivedAt, "2026-12-19T01:00:00Z");
assert.equal(fx.dependencyArchiveCases.invalidHistoryDependency.status, 409);
assert.equal(fx.dependencyArchiveCases.invalidHistoryDependency.code, "SESSION_ARCHIVED");
assert.equal(fx.dependencyArchiveCases.invalidHistoryDependency.archive, true);
assert.equal(fx.dependencyArchiveCases.unknownDependency.status, 503);
assert.equal(fx.dependencyArchiveCases.unknownDependency.archive, false);
assert.equal(fx.dependencyArchiveCases.firstInvalidNewAttachment.archiveUnrelatedHistory, false);
assert.equal(fx.citationOpenCases.sourceUnavailable.code, "SOURCE_UNAVAILABLE");
assert.equal(fx.citationOpenCases.visitTargetConflict.code, "VISIT_TARGET_CONFLICT");
assert.equal(fx.citationOpenCases.success.status, 302);
assert.equal(fx.attachmentOpenCases.missing.code, "ATTACHMENT_MISSING");
assert.equal(fx.attachmentOpenCases.expired.code, "ATTACHMENT_EXPIRED");
assert.equal(fx.attachmentOpenCases.storageUnknown.status, 503);
assert.equal(fx.attachmentOpenCases.otherOwnerOrUnknown.status, 404);
assert.equal(fx.deleteRecoveryCases.pending.confirmation, "PENDING");
assert.equal(fx.deleteRecoveryCases.pending.businessCommitted, true);
assert.equal(fx.deleteRecoveryCases.confirmed.replaySameOperationId, true);
const deleteSessionResponse = spec.paths["/qa/sessions/{sessionId}"].delete.responses["204"];
assert.equal(deleteSessionResponse.headers["X-Recovery-Operation-Id"].required, true);
assert.deepEqual(deleteSessionResponse.headers["X-Recovery-Confirmation"].schema.enum, [
  "CONFIRMED",
  "PENDING",
]);

// ---- X10 model task projection and X15 SSE subscription ----
assert.ok(fx.modelTaskStates.includes(fx.modelTaskStatus.state));
assert.equal(
  fx.modelTaskStatus.total,
  fx.modelTaskStatus.succeeded + fx.modelTaskStatus.failed + fx.modelTaskStatus.remaining,
);
assert.ok(
  fx.modelTaskStatus.succeeded >= 0 &&
    fx.modelTaskStatus.failed >= 0 &&
    fx.modelTaskStatus.remaining >= 0,
);
const sseOperation = spec.paths["/qa/sessions/{sessionId}/events"].get;
assert.equal(operationParam(sseOperation, "Last-Event-ID").schema.pattern, "^(0|[1-9][0-9]*)$");
assert.equal(sseOperation.responses["429"], undefined);
assert.equal(
  spec.components.responses.RateLimited.headers["Retry-After"].$ref,
  "#/components/headers/RetryAfter",
);

// ---- URI, enum, nullable, decimal string and no-store checks ----
function resolveHeaderSchema(header) {
  if (header.$ref) {
    const name = header.$ref.split("/").at(-1);
    return spec.components.headers[name]?.schema;
  }
  return header.schema;
}
assert.equal(spec.components.headers.NoStore.schema.const, "no-store");
for (const [id, method, path, , status] of newOperations) {
  const operation = spec.paths[path][method];
  const response = operation.responses[String(status)];
  if (status === 302) {
    assert.equal(response.headers.Location.schema.format, "uri", id + " Location URI");
    assert.equal(response.headers["Cache-Control"].schema.const, "private, no-store");
  } else if (status === 204) {
    assert.equal(response.headers["X-Recovery-Confirmation"].schema.enum.includes("PENDING"), true);
  } else if (id === "QA-03") {
    assert.equal(response.headers["Cache-Control"].schema.const, "no-store");
  } else {
    assert.equal(resolveHeaderSchema(response.headers["Cache-Control"]).const, "no-store", id);
    assert.ok(response.content["application/json"].schema.$ref, id + " JSON schema ref");
  }
  for (const [code, errorResponse] of Object.entries(operation.responses)) {
    if (errorResponse.$ref) {
      const named = spec.components.responses[errorResponse.$ref.split("/").at(-1)];
      if (named?.headers?.["Cache-Control"]) {
        assert.equal(
          resolveHeaderSchema(named.headers["Cache-Control"]).const,
          "no-store",
          id + " " + code,
        );
      }
    }
  }
}
assert.equal(schemas.QaAttachmentUploadTicket.properties.putUrl.format, "uri");
assert.equal(
  schemas.GenerationAccepted.properties.streamUrl.pattern,
  "^/api/v1/qa/sessions/[0-9a-fA-F-]{36}/events$",
);
assert.equal(schemas.SessionSnapshot.properties.messages.maxItems, 40);
assertMatches("QA sync at connection", schemas.QaSseEvent, {
  id: "10",
  event: "sync",
  data: { historyRevision: "5" },
});
assertMatches("QA sync after path change", schemas.QaSseEvent, {
  id: "11",
  event: "sync",
  data: {},
});
assertRejects("QA sync must not carry messages", schemas.QaSseEvent, {
  id: "11",
  event: "sync",
  data: { messages: [] },
});
assert.deepEqual(schemas.QaSseEventName.enum, [
  "sync",
  "snapshot",
  "path_changed",
  "sources",
  "delta",
  "completed",
  "failed",
  "query_usage_updated",
  "session_deleted",
  "subscription_closed",
]);
assert.deepEqual(schemas.QaOriginType.enum, [
  "DIRECT",
  "COURSE",
  "SECTION",
  "MATERIAL",
  "PRACTICE",
]);
assert.deepEqual(schemas.QaThinkingLevel.enum, ["OFF", "LOW", "MEDIUM", "HIGH"]);
assert.equal(schemas.QaEffectiveThinkingLevel, undefined);
assert.equal(
  schemas.QaEffectiveGenerationOptions.properties.thinkingLevel.$ref,
  "#/components/schemas/QaThinkingLevel",
);
assert.deepEqual(schemas.QaAssistantStatus.enum, ["QUEUED", "RUNNING", "COMPLETED", "FAILED"]);
assert.deepEqual(schemas.AttachmentView.properties.availability.enum, [
  "AVAILABLE",
  "EXPIRED",
  "MISSING",
]);
assert.deepEqual(schemas.CitationView.properties.availability.enum, [
  "AVAILABLE",
  "UNAVAILABLE",
  "UNKNOWN",
]);
assert.deepEqual(schemas.LLMQuotaResetReceipt.properties.scope.enum, ["SELECTED", "ALL"]);
for (const [schemaName, field] of [
  ["QaSseSnapshotEvent", "id"],
  ["QaSsePathChangedEvent", "id"],
  ["QaSseSourcesEvent", "id"],
  ["QaSseDeltaEvent", "id"],
  ["QaSseCompletedEvent", "id"],
  ["QaSseFailedEvent", "id"],
  ["QaSseQueryUsageUpdatedEvent", "id"],
  ["QaSseSessionDeletedEvent", "id"],
  ["SessionSnapshot", "historyRevision"],
  ["SessionSnapshot", "throughSeq"],
  ["QaAskBase", "historyRevision"],
  ["GenerationAccepted", "historyRevision"],
  ["QaSseCompletedData", "historyRevision"],
  ["QaSseFailedData", "historyRevision"],
  ["QaActivateAnswerRequest", "expectedHistoryRevision"],
]) {
  assert.equal(schemas[schemaName].properties[field].type, "string", schemaName + "." + field);
  assert.equal(
    schemas[schemaName].properties[field].pattern,
    "^(0|[1-9][0-9]*)$",
    schemaName + "." + field,
  );
}
assert.equal(
  operationParam(
    spec.paths["/qa/sessions/{sessionId}/messages/{messageId}"].delete,
    "expectedHistoryRevision",
  ).schema.pattern,
  "^(0|[1-9][0-9]*)$",
);
assert.equal(
  operationParam(
    spec.paths["/qa/sessions/{sessionId}/messages/{messageId}"].delete,
    "expectedHistoryRevision",
  ).required,
  true,
);
assert.equal(schemas.QaSseSubscriptionClosedEvent.required.includes("id"), false);
assert.equal(schemas.QaSseSubscriptionClosedEvent.properties.id, undefined);
assert.equal(schemas.QaSseFailedEvent.properties.id.pattern, "^(0|[1-9][0-9]*)$");
const openApiText = JSON.stringify(spec);
for (const oldName of ["QaPartKind", "QaPartView", "markdownAppend"]) {
  assert.equal(openApiText.includes(oldName), false, "old contract token remains: " + oldName);
}

// ---- Shared OpenAPI examples ----
const examples = exampleSpec.components.examples;
assert.ok(examples);
assert.deepEqual(
  Object.keys(examples).sort(),
  [
    "A31PolicyUpdate",
    "A32AllRequest",
    "A32SelectedRequest",
    "A32StaleConflict",
    "QaAssistantEmptyThinking",
    "QaDualChannelDeltas",
    "QaFailedReplayTerminal",
    "QaSparseCitationOrdinals",
    "ReadOnlyEvidenceMinimal",
  ].sort(),
  "every shared OpenAPI example must be checked",
);
assert.equal(examples.QaAssistantEmptyThinking.value.thinking, null);
assert.equal(typeof examples.QaAssistantEmptyThinking.value.content, "string");
assertMatches(
  "example empty thinking",
  schemas.QaAssistantMessage,
  examples.QaAssistantEmptyThinking.value,
);
for (const frame of examples.QaDualChannelDeltas.value) {
  assertMatches("example dual channel", schemas.QaSseEvent, frame);
  assert.deepEqual(Object.keys(frame.data).sort(), ["answerVersionId", "channel", "textAppend"]);
  assert.ok(typeof frame.data.textAppend === "string" && frame.data.textAppend.length > 0);
}
assert.deepEqual(
  [...new Set(examples.QaDualChannelDeltas.value.map((frame) => frame.data.channel))].sort(),
  ["CONTENT", "THINKING"],
);
assertMatches("example failed replay", schemas.QaSseEvent, examples.QaFailedReplayTerminal.value);
assertMatches(
  "example A-32 request",
  schemas.LLMQuotaResetRequest,
  examples.A32SelectedRequest.value,
);
assert.deepEqual(Object.keys(examples.A32SelectedRequest.value).sort(), [
  "expectedGlobalResetEpoch",
  "expectedPolicyRevision",
  "reason",
  "scope",
  "selectedAccounts",
]);
assert.equal(examples.A32SelectedRequest.value.selectedAccounts.length, 2);
assert.equal(Object.hasOwn(examples.A32SelectedRequest.value, "accountIds"), false);
const selectedExampleAccounts = examples.A32SelectedRequest.value.selectedAccounts;
assert.equal(
  new Set(selectedExampleAccounts.map((entry) => entry.accountId)).size,
  selectedExampleAccounts.length,
);
for (const entry of selectedExampleAccounts) {
  assert.deepEqual(Object.keys(entry).sort(), ["accountId", "expectedAccountResetEpoch"]);
  assert.ok(uuidPattern.test(entry.accountId));
  assert.ok(Number.isSafeInteger(entry.expectedAccountResetEpoch));
  assert.ok(entry.expectedAccountResetEpoch >= 1);
}
assertMatches(
  "example A-32 ALL request",
  schemas.LLMQuotaResetRequest,
  examples.A32AllRequest.value,
);
assert.deepEqual(Object.keys(examples.A32AllRequest.value).sort(), [
  "confirmation",
  "expectedPolicyRevision",
  "reason",
  "scope",
]);
assert.equal(examples.A32AllRequest.value.confirmation, "RESET_ALL_USERS");
assertMatches(
  "example A-31 result",
  schemas.LLMQuotaPolicyUpdateResult,
  examples.A31PolicyUpdate.value,
);
assert.equal(
  examples.A31PolicyUpdate.value.policy.globalResetEpoch,
  examples.A31PolicyUpdate.value.globalResetEpoch,
);
const conflictErrors = examples.A32StaleConflict.value.errors;
assert.ok(Array.isArray(conflictErrors) && conflictErrors.length > 0);
for (const error of conflictErrors) {
  assert.deepEqual(Object.keys(error).sort(), ["code", "status"]);
  assert.ok([409, 422].includes(error.status));
  assert.equal(typeof error.code, "string");
}
assert.ok(
  conflictErrors.some((item) => item.status === 409 && item.code === "ACCOUNT_SELECTION_STALE"),
);
assert.ok(
  conflictErrors.some(
    (item) => item.status === 409 && item.code === "QUOTA_POLICY_REVISION_CONFLICT",
  ),
);
assert.ok(
  conflictErrors.some(
    (item) => item.status === 422 && item.code === "QUOTA_RESET_CONFIRMATION_REQUIRED",
  ),
);
assertMatches(
  "example QA-09 evidence",
  schemas.ReadOnlyEvidence,
  examples.ReadOnlyEvidenceMinimal.value,
);
assert.equal(Object.hasOwn(examples.ReadOnlyEvidenceMinimal.value, "thinking"), false);
assert.ok(schemas.CitationView.required.includes("ordinal"));
const sparseExample = examples.QaSparseCitationOrdinals.value;
assert.ok(uuidPattern.test(sparseExample.answerVersionId));
assert.ok(typeof sparseExample.content === "string" && sparseExample.content.includes("[cite:3]"));
assert.ok(Array.isArray(sparseExample.finalCitations) && sparseExample.finalCitations.length > 0);
for (const citation of sparseExample.finalCitations) {
  assertMatches("example sparse citation", schemas.CitationView, citation);
  assert.equal(citation.ordinal, 3);
}
