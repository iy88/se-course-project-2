import { readFileSync } from "node:fs";
import assert from "node:assert/strict";
import { test } from "node:test";
import axios from "axios";
import {
  createApiClient,
  parseQaCitationOrdinals,
  qaCitationProjection,
  quotaResetFingerprintInput,
  resolveQaCitationOrdinals,
} from "../src/index.ts";
import * as fx from "../../contracts/test/i03-fixtures.mjs";

function mockClient(t) {
  const requests = [];
  const adapter = t.mock.fn(async (config) => {
    requests.push(config);
    return { data: {}, status: 200, headers: {}, config };
  });
  t.mock.method(
    axios,
    "create",
    (config) => new axios.Axios({ ...axios.defaults, ...config, adapter }),
  );
  return { client: createApiClient(), requests };
}

test("shared citation parser handles cross-frame, sparse and fenced markers", () => {
  assert.equal(fx.crossFrameCitation.frames.join(""), fx.crossFrameCitation.content);
  assert.deepEqual(parseQaCitationOrdinals(fx.crossFrameCitation.content), [3]);
  assert.deepEqual(
    resolveQaCitationOrdinals(fx.crossFrameCitation.content, fx.crossFrameCitation.sourceSummaries),
    [3],
  );
  assert.deepEqual(resolveQaCitationOrdinals(fx.crossFrameCitation.content, [fx.citationView]), []);
  assert.deepEqual(parseQaCitationOrdinals(fx.sparseCitations.content), [3]);
  for (const sample of fx.citationMarkerCases.valid) {
    assert.deepEqual(parseQaCitationOrdinals(sample.content), sample.expected, sample.name);
  }
  for (const sample of fx.citationMarkerCases.invalid) {
    assert.deepEqual(parseQaCitationOrdinals(sample.content), sample.expected, sample.name);
  }
});

test("sentence projection keeps punctuation and leaves unbound markers untouched", () => {
  const sources = [{ ordinal: 3 }];
  const view = qaCitationProjection("温差为 4.8℃ [cite:3]。", sources);
  assert.deepEqual(view.lines, ["温差为 4.8℃。", "[cite:3]"]);
  assert.deepEqual([...view.markerLines], [1]);
  assert.deepEqual(view.ordinals, [3]);
  const unbound = "未绑定 [cite:9]。";
  assert.deepEqual(qaCitationProjection(unbound, sources).lines, [unbound]);
});

test("streamed quote and list continuations stay literal before a cited paragraph", () => {
  const sources = [1, 2, 3].map((ordinal) => ({ ordinal }));
  const frames = ["> 引文\r", "\n续行 [ci", "te:1]。\r\n\r\n- 列表\n  续行 [cite:2]", "。"];
  let content = "";
  for (const frame of frames) {
    content += frame;
    assert.deepEqual(qaCitationProjection(content, sources).ordinals, []);
  }
  const view = qaCitationProjection(content + "\n\n正文 [cite:3]。", sources);
  assert.deepEqual(view.ordinals, [3]);
  assert.deepEqual(view.lines, [
    "> 引文",
    "续行 [cite:1]。",
    "",
    "- 列表",
    "  续行 [cite:2]。",
    "",
    "正文。",
    "[cite:3]",
  ]);
  assert.deepEqual([...view.markerLines], [7]);
});

test("quota reset fingerprint canonicalizes sorted account epochs and all fields", () => {
  const canonical = quotaResetFingerprintInput(fx.quotaResetFingerprint.canonical);
  const reordered = quotaResetFingerprintInput(fx.quotaResetFingerprint.reorderedSame);
  assert.deepEqual(reordered, canonical);
  assert.deepEqual(canonical.selectedAccounts, fx.resetSelectedCanonicalAccounts);
  assert.notDeepEqual(
    quotaResetFingerprintInput(fx.quotaResetFingerprint.changedAccountEpoch),
    canonical,
  );
  assert.notDeepEqual(
    quotaResetFingerprintInput(fx.quotaResetFingerprint.changedPolicy),
    canonical,
  );
  assert.notDeepEqual(
    quotaResetFingerprintInput(fx.quotaResetFingerprint.changedGlobal),
    canonical,
  );
  assert.notDeepEqual(
    quotaResetFingerprintInput(fx.quotaResetFingerprint.changedReason),
    canonical,
  );
  assert.equal(quotaResetFingerprintInput(fx.resetAllRequest).scope, "ALL");
});

test("QA client covers list, activate, delete message and delete session paths", async (t) => {
  const { client, requests } = mockClient(t);
  const sessionId = fx.ids.session;
  await client.qa.listSessions({ page: 2, size: 20 });
  await client.qa.activateAnswer(sessionId, fx.activateAnswerRequest);
  await client.qa.deleteUserMessage(sessionId, fx.ids.question, "2");
  await client.qa.deleteSession(sessionId);
  assert.equal(requests[0].method, "get");
  assert.equal(requests[0].url, "/qa/sessions");
  assert.deepEqual(requests[0].params, { page: 2, size: 20 });
  assert.equal(requests[1].method, "put");
  assert.equal(requests[1].url, "/qa/sessions/" + sessionId + "/active-answer");
  assert.deepEqual(JSON.parse(requests[1].data), fx.activateAnswerRequest);
  assert.equal(requests[1].withXSRFToken, true);
  assert.equal(requests[2].method, "delete");
  assert.equal(requests[2].url, "/qa/sessions/" + sessionId + "/messages/" + fx.ids.question);
  assert.deepEqual(requests[2].params, { expectedHistoryRevision: "2" });
  assert.equal(requests[3].method, "delete");
  assert.equal(requests[3].url, "/qa/sessions/" + sessionId);
  assert.equal(requests[3].withXSRFToken, true);
  assert.throws(() => client.qa.deleteUserMessage(sessionId, fx.ids.question, "02"), TypeError);
  assert.throws(() => client.qa.getSession(sessionId, "not-a-uuid"), TypeError);
});

test("admin quota client methods pass idempotency keys and request bodies unchanged", async (t) => {
  const { client, requests } = mockClient(t);
  await client.adminAccounts.quotaDetail(fx.ids.student);
  await client.adminAccounts.quotaPolicy();
  await client.adminAccounts.updateQuotaPolicy(fx.policyUpdateRequest, "policy-key-1");
  await client.adminAccounts.resetQuota(fx.resetSelectedRequest, "reset-key-1");
  await client.adminAccounts.resetQuota(fx.resetAllRequest, "reset-key-2");
  assert.equal(requests[0].url, "/admin/accounts/" + fx.ids.student + "/llm-quota");
  assert.equal(requests[1].url, "/admin/llm-quota-policy");
  assert.equal(requests[2].method, "put");
  assert.equal(requests[2].url, "/admin/llm-quota-policy");
  assert.equal(requests[2].headers["Idempotency-Key"], "policy-key-1");
  assert.deepEqual(JSON.parse(requests[2].data), fx.policyUpdateRequest);
  assert.equal(requests[3].method, "post");
  assert.equal(requests[3].url, "/admin/llm-quota-resets");
  assert.equal(requests[3].headers["Idempotency-Key"], "reset-key-1");
  assert.deepEqual(JSON.parse(requests[3].data), fx.resetSelectedRequest);
  assert.deepEqual(JSON.parse(requests[4].data), fx.resetAllRequest);
  assert.equal(requests[4].headers["Idempotency-Key"], "reset-key-2");
});

test("sentence citations exclude Markdown examples and intersect frozen ordinals", () => {
  const answer =
    "温差为 4.8℃。[cite:1,2]\n> 这里演示。[cite:3]\n~~~\n示例。[cite:4]\n~~~\n$$\n公式。[cite:5]\n[cite:6]\n$$\n转义。\\[cite:7]\n行内 [cite:8] 不激活。\n未绑定。[cite:9]";
  assert.deepEqual(parseQaCitationOrdinals(answer), [1, 2, 9]);
  assert.deepEqual(resolveQaCitationOrdinals(answer, [{ ordinal: 1 }, { ordinal: 2 }]), [1, 2]);
});

test("shared Java and browser citation cases", () => {
  const cases = readFileSync(
    new URL("../../../../backend/qa/src/test/resources/citation-cases.tsv", import.meta.url),
    "utf8",
  );
  for (const row of cases.trim().split(/\r?\n/u)) {
    const [expected, raw] = row.split("\t");
    const content = raw.replaceAll("\\n", "\n");
    assert.deepEqual(
      parseQaCitationOrdinals(content),
      expected === "-" ? [] : expected.split(",").map(Number),
      content,
    );
  }
});
