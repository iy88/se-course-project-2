import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";

const readText = (relative) => readFileSync(new URL(relative, import.meta.url), "utf8");
const fixture = JSON.parse(
  readText("../../../../docs/design/implementation-plan/iteration-03/contract-fixtures.json"),
);
const byId = new Map(fixture.cases.map((item) => [item.id, item]));
const item = (id) => {
  const found = byId.get(id);
  assert.ok(found, "missing design fixture " + id);
  return found;
};

function stable(value) {
  if (Array.isArray(value)) return value.map(stable);
  if (value && typeof value === "object") {
    return Object.fromEntries(
      Object.keys(value)
        .sort()
        .map((key) => [key, stable(value[key])]),
    );
  }
  return value;
}

function assertMessage(message) {
  assert.ok(Object.hasOwn(message, "thinking"), "thinking must be present");
  assert.ok(message.thinking === null || typeof message.thinking === "string");
  assert.equal(typeof message.content, "string");
  assert.equal(Object.hasOwn(message, "parts"), false, "parts must not survive on the wire");
}

function assertDelta(event) {
  assert.equal(event.event, "delta");
  assert.deepEqual(Object.keys(event.data).sort(), ["answerVersionId", "channel", "textAppend"]);
  assert.ok(["CONTENT", "THINKING"].includes(event.data.channel));
  assert.ok(typeof event.data.textAppend === "string" && event.data.textAppend.length > 0);
}

test("I03 design fixture is v3 and covers the K contract decisions", () => {
  assert.equal(fixture.version, "I03-design-v3");
  for (const id of [
    "QA-STREAM",
    "QA-EMPTY-THINKING",
    "QA-DUAL-CHANNEL",
    "QA-CROSS-FRAME-CITE",
    "QA-SPARSE-ORDINAL",
    "QA-MULTITURN",
    "QA-FAILURE-REPLAY",
    "QA-CALL-TRACE",
    "QA-PLAN-TRACE",
    "QA-CALL-RETRY",
    "FEEDBACK-MINIMAL",
    "A-32-SELECTED",
    "A-32-SELECTED-STALE",
    "A-32-LEGACY-REJECT",
    "A-32-ALL",
    "A-32-READ-VIEW",
    "QA-NEW-ATTACHMENT-EXPIRED",
  ]) {
    item(id);
  }
});

test("assistant messages keep one raw content string and nullable thinking", () => {
  for (const id of ["QA-EMPTY-THINKING", "QA-DUAL-CHANNEL", "QA-FAILURE-REPLAY"]) {
    assertMessage(item(id).message);
  }
  assert.equal(item("QA-EMPTY-THINKING").message.thinking, null);
  assert.equal(typeof item("QA-EMPTY-THINKING").message.content, "string");
});

test("delta frames use channel and textAppend and preserve exact characters", () => {
  const stream = item("QA-STREAM");
  const sourcesIndex = stream.events.findIndex((event) => event.event === "sources");
  const firstDelta = stream.events.findIndex((event) => event.event === "delta");
  assert.ok(sourcesIndex >= 0 && sourcesIndex < firstDelta);
  const deltas = stream.events.filter((event) => event.event === "delta");
  deltas.forEach(assertDelta);
  const content = deltas
    .filter((event) => event.data.channel === "CONTENT")
    .map((event) => event.data.textAppend)
    .join("");
  const thinking = deltas
    .filter((event) => event.data.channel === "THINKING")
    .map((event) => event.data.textAppend)
    .join("");
  assert.equal(content, stream.expect.retainedContent);
  assert.equal(thinking, stream.expect.retainedThinking);

  const dual = item("QA-DUAL-CHANNEL");
  dual.events.filter((event) => event.event === "delta").forEach(assertDelta);
  assert.equal(dual.message.content, dual.expect.content);
  assert.equal(dual.message.thinking, dual.expect.thinking);
  assert.equal(dual.message.content.includes("\r\n"), true);
  assert.equal(dual.message.content.includes("```text"), true);
  assert.equal(dual.message.content.includes("😀"), true);
});

test("cross-frame citations, sparse ordinals and sources stay within the answer version", () => {
  const cross = item("QA-CROSS-FRAME-CITE");
  const deltas = cross.events.filter((event) => event.event === "delta");
  deltas.forEach(assertDelta);
  assert.equal(deltas.map((event) => event.data.textAppend).join(""), cross.expect.content);
  assert.ok(cross.expect.content.includes("[cite:3]"));

  const sparse = item("QA-SPARSE-ORDINAL");
  const ordinals = sparse.sourceSummaries.map((source) => source.ordinal);
  assert.deepEqual(ordinals, [1, 3]);
  assert.equal(new Set(ordinals).size, ordinals.length);
  assert.ok(ordinals.every((value) => Number.isInteger(value) && value >= 1));
  assert.deepEqual(sparse.expect.finalOrdinals, [3]);
  assert.equal(sparse.expect.invalidMarkerGrantsAccess, false);

  const stream = item("QA-STREAM");
  const sources = stream.events.find((event) => event.event === "sources").data;
  const finalCitations = stream.events.find((event) => event.event === "completed").data
    .finalCitations;
  const sentIds = new Set(sources.sourceSummaries.map((source) => source.citationId));
  assert.ok(finalCitations.every((citation) => sentIds.has(citation.citationId)));
  assert.ok(finalCitations.length <= sources.sourceSummaries.length);
});

test("multi-turn, failure replay and call traces bind actual attempts and object ids", () => {
  const multi = item("QA-MULTITURN");
  assert.equal(multi.expect.thinkingInNextInput, false);
  assert.equal(multi.expect.previousThinkingVisibleInHistory, true);
  assert.ok(multi.nextInputMessageIds.includes(multi.ids.previousQuestion));
  assert.ok(multi.nextInputMessageIds.includes(multi.ids.previousAnswer));
  assert.equal(multi.sourceChange.removedVersionIds.length > 0, true);
  assert.equal(multi.sourceChange.addedVersionIds.length > 0, true);

  const failure = item("QA-FAILURE-REPLAY");
  assert.equal(failure.message.status, "FAILED");
  assert.equal(failure.message.content, failure.expect.content);
  assert.equal(failure.message.thinking, failure.expect.thinking);
  assert.equal(failure.terminal.event, "failed");
  assert.equal(failure.expect.replay, "no-op");
  assert.equal(failure.expect.retryCreatesNewAnswerVersion, true);

  const trace = item("QA-CALL-TRACE");
  const call = trace.call;
  assert.equal(call.callId, trace.expect.actualCallId);
  assert.equal(call.outputMessageId, trace.expect.outputMessageId);
  assert.equal(call.outputState, "COMPLETE");
  assert.equal(call.retryOfCallId, null);
  for (const key of [
    "bytes",
    "base64",
    "dataUri",
    "sdkRequest",
    "requestPayload",
    "objectKey",
    "signedUrl",
  ]) {
    assert.equal(Object.hasOwn(call, key), false, "call trace must not persist " + key);
  }
  const domains = Object.fromEntries(call.objectRefs.map((ref) => [ref.domain, ref]));
  assert.equal(domains.QA_ATTACHMENT_ORIGINAL.objectId, trace.objectIds.attachmentObject);
  assert.equal(domains.QA_ATTACHMENT_IMAGE.objectId, trace.objectIds.derivedObject);
  assert.equal(domains.MATERIAL_EVIDENCE_IMAGE.objectId, trace.objectIds.materialObject);
  assert.ok(
    call.objectRefs.every((ref) => !Object.hasOwn(ref, "content") && !Object.hasOwn(ref, "bytes")),
  );

  const retry = item("QA-CALL-RETRY");
  assert.notEqual(retry.retryCall.callId, retry.firstCall.callId);
  assert.equal(retry.retryCall.retryOfCallId, retry.firstCall.callId);
  assert.equal(retry.expect.calls, 2);
  assert.equal(retry.expect.retried, 1);

  const plan = item("QA-PLAN-TRACE");
  assert.equal(plan.disabled.call, null);
  assert.equal(plan.disabled.fallbackReason, "DISABLED");
  assert.equal(plan.called.call.purpose, "QA_PLAN");
  assert.notEqual(plan.called.call.outputMessageId, plan.called.answerMessageId);
  assert.equal(plan.fallback.call, null);
  assert.equal(plan.fallback.fallbackReason, "LOCAL_FALLBACK");
});

test("feedback projection is minimal and A-32 follows D7", () => {
  const feedback = item("FEEDBACK-MINIMAL").evidence;
  assert.equal(Object.hasOwn(feedback, "thinking"), false);
  assert.equal(typeof feedback.answerContent, "string");
  assert.equal(Object.hasOwn(feedback, "planOutput"), false);
  assert.equal(Object.hasOwn(feedback, "context"), false);
  assert.deepEqual(
    feedback.citationIds,
    feedback.citations.map((citation) => citation.citationId),
  );

  const selected = item("A-32-SELECTED");
  const request = selected.request;
  assert.deepEqual(Object.keys(request).sort(), [
    "expectedGlobalResetEpoch",
    "expectedPolicyRevision",
    "reason",
    "scope",
    "selectedAccounts",
  ]);
  assert.equal(Object.hasOwn(request, "accountIds"), false);
  assert.ok(Array.isArray(request.selectedAccounts) && request.selectedAccounts.length === 2);
  assert.ok(
    request.selectedAccounts.every(
      (entry) =>
        Number.isInteger(entry.expectedAccountResetEpoch) && entry.expectedAccountResetEpoch >= 1,
    ),
  );
  assert.deepEqual(Object.keys(request.selectedAccounts[0]).sort(), [
    "accountId",
    "expectedAccountResetEpoch",
  ]);
  assert.deepEqual(
    stable(selected.expect.fingerprintAccountPairs),
    stable(
      [...request.selectedAccounts]
        .sort((a, b) => a.accountId.localeCompare(b.accountId))
        .map(({ accountId, expectedAccountResetEpoch }) => ({
          accountId,
          expectedAccountResetEpoch,
        })),
    ),
  );

  assert.equal(item("A-32-SELECTED-STALE").expect.status, 409);
  assert.equal(item("A-32-SELECTED-STALE").expect.code, "ACCOUNT_SELECTION_STALE");
  assert.equal(item("A-32-LEGACY-REJECT").expect.status, 422);
  assert.equal(item("A-32-LEGACY-REJECT").expect.code, "INPUT_INVALID");
  assert.equal(Object.hasOwn(item("A-32-ALL").request, "selectedAccounts"), false);
  assert.equal(item("A-32-ALL").request.confirmation, "RESET_ALL_USERS");
  assert.equal(item("A-32-READ-VIEW").expect.listDetailFieldsMatchA29, true);
});

test("design sources remove duplicate TC ids and record D1-D7 plus freeze names", () => {
  const taskCard = readText("../../../../docs/design/test-cases/TASK-001-详细设计验证.md");
  const primary = taskCard
    .split("\n")
    .map((line) => line.match(/^\| (TC-(?:QA|STREAM)-\d+) \|/u))
    .filter(Boolean)
    .map((match) => match[1]);
  assert.equal(new Set(primary).size, primary.length, "duplicate primary TC rows remain");
  for (const id of ["TC-QA-35", "TC-QA-36", "TC-STREAM-09"]) assert.ok(primary.includes(id));
  const contract = readText(
    "../../../../docs/design/implementation-plan/iteration-03/00-public-contract.md",
  );
  for (const token of [
    "D1",
    "D2",
    "D3",
    "D4",
    "D5",
    "D6",
    "D7",
    "thinking",
    "content",
    "textAppend",
    "expectedAccountResetEpoch",
    "expectedGlobalResetEpoch",
    "ACCOUNT_SELECTION_STALE",
  ]) {
    assert.ok(contract.includes(token), "public contract must freeze " + token);
  }
  assert.ok(readText("../../../../docs/design/test-cases/LLM额度管理.md").includes("TC-QM-23"));
});

test("storage contract aligns with the V10 QA baseline and keeps logical attempts separate", () => {
  const storage = readText(
    "../../../../docs/design/implementation-plan/iteration-03/storage-contract.md",
  );
  const migration = "V10__qa_baseline.sql";
  const sql = readText(
    "../../../../backend/database-migrations/src/main/resources/db/migration/" + migration,
  );
  assert.ok(storage.includes(migration));
  for (const table of [
    "qa_llm_message",
    "qa_llm_call",
    "qa_llm_call_input",
    "qa_llm_call_input_object",
  ]) {
    assert.ok(sql.includes(`CREATE TABLE public.${table} (`));
    assert.ok(storage.includes(table), "storage contract must document " + table);
  }
  assert.match(sql, /FOREIGN KEY \(call_id\)\s+REFERENCES public\.model_attempt \(call_id\)/u);
  assert.doesNotMatch(
    sql,
    /FOREIGN KEY \([^)]*\b(?:stream_attempt_id|attempt_id)\b[^)]*\)\s+REFERENCES public\.model_attempt\b/u,
  );
  assert.doesNotMatch(
    sql,
    /\b(?:qa_answer_part|qa_part_citation|raw_message_id|payload_format)\b/u,
  );
  for (const doc of [
    readText("../../../../docs/design/implementation-plan/iteration-03/cross-slice-contracts.md"),
    readText("../../../../docs/design/implementation-plan/iteration-03/00-public-contract.md"),
  ]) {
    for (const token of [
      "qa_generation.stream_attempt_id",
      "qa_stream_batch.attempt_id",
      "model_completion_receipt.attempt_id",
      "model_attempt",
    ]) {
      assert.ok(doc.includes(token), "contract docs must state logical attempt rule: " + token);
    }
  }
});
