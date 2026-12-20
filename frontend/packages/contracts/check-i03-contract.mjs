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
  qaHref,
  qaSessionHref,
} from "./src/qa-navigation.ts";

const read = (path) => JSON.parse(readFileSync(new URL(path, import.meta.url), "utf8"));
const spec = read("../../../backend/backend-app/src/main/resources/static/openapi.json");
const designFixtures = read(
  "../../../docs/design/implementation-plan/iteration-03/contract-fixtures.json",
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
  assert.equal(operation["x-implementation-status"], "planned", id + " must be planned");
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
assert.equal(operationParam(adminAccounts, "accountId").schema.format, "uuid");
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
assert.equal(schemas.AdminAccountView.required.includes("quotaSummary"), false);
assert.ok(schemas.AdminAccountView.properties.quotaSummary);
assert.ok(operationParam(spec.paths["/admin/accounts"].get, "size"));
assert.equal(schemas.BudgetMode.enum.includes("ADMIN_EXEMPT"), true);

// ---- Design fixtures ----
assertMatches("design QA-ASK request", schemas.GenerationRequest, designCase("QA-ASK").request);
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
  (designContext.contextUsage.usedInputTokens /
    designContext.contextUsage.effectiveInputLimitTokens) *
    100,
  designContext.expect.usedPercent,
);
assert.equal(
  Math.min(
    designContext.contextUsage.contextLimitTokens - designContext.contextUsage.maxOutputTokens,
    designContext.contextUsage.effectiveInputLimitTokens,
  ),
  designContext.contextUsage.effectiveInputLimitTokens,
);
for (const event of designCase("QA-STREAM").events) {
  assertMatches("design SSE " + event.event, schemas.QaSseEvent, event);
  assertMatches("design SSE data " + event.event, schemas.QaSseEvent, event);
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
  { origin: "MATERIAL", materialVersionId: fx.ids.materialVersion },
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
assertMatches("QA-05 snapshot", schemas.SessionSnapshot, fx.snapshot);
assertMatches("QA-05 legacy snapshot without options", schemas.SessionSnapshot, fx.legacySnapshot);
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
assertRejects("QA-05 options missing version", schemas.QaGenerationOptionsView, {
  requested: fx.generationOptions.requested,
  effective: fx.generationOptions.effective,
});
assertRejects("QA-05 capabilities missing supported levels", schemas.QaGenerationCapabilities, {
  queryRewriteEnabledSupported: true,
  queryRewriteEnabledDefault: false,
  defaultThinkingLevel: "PROVIDER_DEFAULT",
  optionsVersion: "qa-generation-options-v1",
});
assertMatches(
  "QA-05 default options view with null requested level",
  schemas.QaGenerationOptionsView,
  fx.generationOptionsDefault,
);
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
assertRejects("SSE delta missing citations", schemas.QaSseEvent, {
  ...fx.sseEvents.delta,
  data: {
    answerVersionId: fx.ids.answer,
    partId: fx.ids.part,
    kind: "GENERAL",
    markdownAppend: "x",
  },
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
assertMatches(
  "A-13 I02 account without quota summary",
  schemas.AdminAccountView,
  (() => {
    const copy = structuredClone(fx.adminAccount);
    delete copy.quotaSummary;
    return copy;
  })(),
);
assertMatches("A-29 detail", schemas.AccountQuotaDetail, fx.accountQuotaDetail);
assertMatches("A-29 detail exempt unstarted", schemas.AccountQuotaDetail, {
  ...fx.accountQuotaDetail,
  quotaMode: "ADMIN_EXEMPT",
  sevenDay: fx.unstartedQuotaWindow,
  fiveHour: fx.unstartedQuotaWindow,
  debtCost: 0,
  lastConsumedAt: null,
  recentResets: [],
});
assertMatches("A-30 policy", schemas.LLMQuotaPolicyView, fx.quotaPolicy);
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
assertRejects("A-30 missing updater", schemas.LLMQuotaPolicyView, {
  ...fx.quotaPolicy,
  updatedBy: { accountId: fx.ids.admin },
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
  accountIds: [],
});
assertRejects("A-32 selected duplicate", schemas.LLMQuotaResetRequest, {
  ...fx.resetSelectedRequest,
  accountIds: [fx.ids.student, fx.ids.student],
});
assertRejects("A-32 selected over 100", schemas.LLMQuotaResetRequest, {
  ...fx.resetSelectedRequest,
  accountIds: Array.from(
    { length: 101 },
    (_, index) => "00000000-0000-4000-8000-" + String(index + 1).padStart(12, "0"),
  ),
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
]);
assertRejects("ST-07 invalid purpose", schemas.ModelCallAttempt, {
  ...fx.modelCallAttempt,
  purpose: "QA_UNKNOWN",
});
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
assert.equal(qaHref(null), "/qa");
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
