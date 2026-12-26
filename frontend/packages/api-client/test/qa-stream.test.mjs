import {
  prependHistory,
  readHistoryPage,
} from "../../../apps/user-web/src/features/qa/message-pages.ts";
import assert from "node:assert/strict";
import { test } from "node:test";
import {
  SseParser,
  applyHttpSnapshot,
  applyStreamEvent,
  initialConversation,
  normalizeSeq,
} from "../../../apps/user-web/src/features/qa/stream.ts";
import {
  citation,
  completedSnapshot,
  knownUsage,
} from "../../../apps/user-web/e2e/support/fake-qa-api.mjs";

const frame = (id, event, data) =>
  `${id === null ? "" : `id: ${id}\n`}event: ${event}\ndata: ${JSON.stringify(data)}\n\n`;
const answerId = "33333333-3333-4333-8333-333333333331";
const delta = {
  answerVersionId: answerId,
  channel: "CONTENT",
  textAppend: "低通",
};

function streamingConversation() {
  const base = completedSnapshot({
    throughSeq: "10",
    historyRevision: "10",
    activeGeneration: { answerVersionId: answerId, state: "RUNNING" },
    messages: [
      {
        messageId: "22222222-2222-4222-8222-222222222221",
        parentMessageId: null,
        role: "USER",
        text: "问题",
        attachments: [],
        createdAt: new Date().toISOString(),
      },
      {
        messageId: answerId,
        parentMessageId: "22222222-2222-4222-8222-222222222221",
        role: "ASSISTANT",
        status: "RUNNING",
        thinking: null,
        content: "",
        queryTokenUsage: {
          inputTokens: null,
          outputTokens: null,
          cacheHitInputTokens: null,
          inputStatus: "UNKNOWN",
          outputStatus: "UNKNOWN",
          cacheHitStatus: "UNKNOWN",
        },
        createdAt: new Date().toISOString(),
      },
    ],
    sourceSummaries: [],
  });
  return initialConversation(base);
}

test("SSE parser tolerates chunk boundaries, CRLF, multi-line data and heartbeats", () => {
  const parser = new SseParser();
  const frames = [];
  const input =
    ": heartbeat\r\n\r\n" +
    'id: 10\r\nevent: delta\r\ndata: {"a":1}\r\n\r\n' +
    "event: snapshot\ndata: line1\ndata: line2\nid: 11\n\n" +
    "event: subscription_closed\ndata: {}\n\n";
  for (let index = 0; index < input.length; index += 7) {
    frames.push(...parser.feed(input.slice(index, index + 7)));
  }
  frames.push(...parser.end());
  assert.equal(frames.length, 3);
  assert.deepEqual(frames[0], { id: "10", event: "delta", data: '{"a":1}' });
  assert.deepEqual(frames[1], { id: "11", event: "snapshot", data: "line1\nline2" });
  assert.deepEqual(frames[2], { id: null, event: "subscription_closed", data: "{}" });
});

test("HTTP snapshots cannot roll back a newer SSE watermark", () => {
  const base = completedSnapshot({ throughSeq: "12", historyRevision: "12" });
  const state = initialConversation(base);
  assert.equal(state.watermark, "12");
  const stale = completedSnapshot({ throughSeq: "11", historyRevision: "11" });
  const ignored = applyHttpSnapshot(state, stale);
  assert.equal(ignored.applied, false);
  assert.equal(ignored.state.snapshot.throughSeq, "12");
  const equal = applyHttpSnapshot(state, { ...base, historyRevision: "13" });
  assert.equal(equal.applied, true);
  assert.equal(equal.state.snapshot.historyRevision, "13");
  const newerRevision = applyHttpSnapshot(equal.state, { ...base, historyRevision: "14" });
  assert.equal(newerRevision.applied, true);
  const staleTie = applyHttpSnapshot(newerRevision.state, { ...base, historyRevision: "13" });
  assert.equal(staleTie.applied, false);
  assert.equal(staleTie.state.snapshot.historyRevision, "14");
});

test("sources replace target citations while terminal keeps the full answer basis", () => {
  const oldCitation = citation("55555555-5555-4555-8555-555555555551", answerId);
  const replacement = citation("55555555-5555-4555-8555-555555555552", answerId);
  const initial = initialConversation(
    completedSnapshot({
      throughSeq: "10",
      historyRevision: "10",
      sourceSummaries: [oldCitation],
    }),
  );
  const changed = applyStreamEvent(initial, {
    id: "11",
    event: "sources",
    data: {
      answerVersionId: answerId,
      basisChanged: true,
      addedVersionIds: [],
      removedVersionIds: [],
      sourceSummaries: [replacement],
    },
  });
  assert.equal(changed.result.effect, "continue");
  assert.deepEqual(changed.state.snapshot.sourceSummaries, [replacement]);
  const terminal = applyStreamEvent(changed.state, {
    id: "12",
    event: "completed",
    data: {
      answerVersionId: answerId,
      state: "COMPLETED",
      historyRevision: "12",
      finalCitations: [],
    },
  });
  assert.deepEqual(terminal.state.snapshot.sourceSummaries, [replacement]);
});

test("stream deltas are idempotent, advance the watermark and reject cursor gaps", () => {
  const initial = streamingConversation();
  const applied = applyStreamEvent(initial, { id: "11", event: "delta", data: delta });
  assert.equal(applied.result.effect, "continue");
  assert.equal(applied.state.watermark, "11");
  assert.equal(applied.state.snapshot.messages[1].status, "RUNNING");
  assert.equal(applied.state.snapshot.messages[1].content, "低通");
  const duplicate = applyStreamEvent(applied.state, {
    id: "11",
    event: "delta",
    data: { ...delta, textAppend: "重复" },
  });
  assert.equal(duplicate.state.snapshot.messages[1].content, "低通");
  const gap = applyStreamEvent(applied.state, {
    id: "13",
    event: "delta",
    data: { ...delta, textAppend: "缺口" },
  });
  assert.equal(gap.result.effect, "reconnect");
  assert.equal(gap.state.watermark, "11");
  assert.equal(gap.state.snapshot.messages[1].content, "低通");
});

test("stream rejects malformed delta payloads without advancing the cursor", () => {
  const initial = streamingConversation();
  for (const data of [
    { answerVersionId: answerId, partId: answerId, kind: "GENERAL", markdownAppend: "旧字段" },
    { ...delta, partId: answerId },
    { ...delta, unknown: null },
    { ...delta, answerVersionId: null },
    { ...delta, channel: null },
    { ...delta, textAppend: null },
    { ...delta, textAppend: "" },
  ]) {
    const applied = applyStreamEvent(initial, { id: "11", event: "delta", data });
    assert.equal(applied.result.effect, "reconnect");
    assert.equal(applied.state, initial);
  }
});

test("terminal, failed, path_changed, closed and deleted events update conversation state", () => {
  const initial = streamingConversation();
  const terminal = applyStreamEvent(initial, {
    id: "11",
    event: "completed",
    data: {
      answerVersionId: answerId,
      state: "COMPLETED",
      historyRevision: "14",
      finalCitations: [],
      queryTokenUsage: knownUsage(30, 12, 4),
      contextUsage: {
        usedInputTokens: 22000,
        contextLimitTokens: 128000,
        effectiveInputLimitTokens: 120000,
        remainingInputTokens: 98000,
        maxOutputTokens: 8000,
        countKind: "EXACT",
      },
    },
  });
  assert.equal(terminal.result.effect, "continue");
  assert.equal(terminal.state.snapshot.messages[1].status, "COMPLETED");
  assert.equal(terminal.state.snapshot.historyRevision, "14");
  assert.equal(terminal.state.snapshot.activeGeneration, null);
  assert.equal(terminal.state.snapshot.contextUsage.usedInputTokens, 22000);

  const partial = applyStreamEvent(initial, { id: "11", event: "delta", data: delta }).state;
  const failed = applyStreamEvent(partial, {
    id: "12",
    event: "failed",
    data: {
      answerVersionId: answerId,
      state: "FAILED",
      historyRevision: "12",
      finalCitations: [],
      code: "MODEL_FAILURE",
      message: "生成失败",
      retryable: true,
    },
  });
  assert.equal(failed.state.snapshot.messages[1].status, "FAILED");
  assert.equal(failed.state.snapshot.messages[1].failureCode, "MODEL_FAILURE");
  assert.equal(failed.state.snapshot.messages[1].content, "低通");
  assert.equal(failed.state.snapshot.activeGeneration, null);
  assert.equal(failed.state.answerNotices[answerId].message, "生成失败");

  const usageUpdated = applyStreamEvent(initial, {
    id: "11",
    event: "query_usage_updated",
    data: { answerVersionId: answerId, queryTokenUsage: knownUsage(7, 3, 1) },
  });
  assert.equal(usageUpdated.result.effect, "continue");
  assert.equal(usageUpdated.state.snapshot.messages[1].queryTokenUsage.inputTokens, 7);

  const replaced = applyStreamEvent(initial, {
    id: "11",
    event: "path_changed",
    data: completedSnapshot({ throughSeq: "11", historyRevision: "11" }),
  });
  assert.equal(replaced.result.effect, "continue");
  assert.equal(replaced.state.snapshot.messages.length, 2);
  assert.equal(replaced.state.snapshot.historyRevision, "11");
  const closed = applyStreamEvent(initial, {
    id: null,
    event: "subscription_closed",
    data: {},
  });
  assert.equal(closed.result.effect, "stop");
  const deleted = applyStreamEvent(initial, {
    id: "11",
    event: "session_deleted",
    data: {},
  });
  assert.equal(deleted.result.effect, "deleted");
  assert.equal(normalizeSeq("00012"), "12");
  assert.equal(frame("1", "snapshot", {}).startsWith("id: 1"), true);
});

test("older pages add citations and navigation without overwriting a concurrent stream", () => {
  const live = streamingConversation();
  live.snapshot.messages[0].parentMessageId = "prior-answer";
  const older = completedSnapshot({
    sessionId: live.snapshot.sessionId,
    historyRevision: live.snapshot.historyRevision,
    throughSeq: "8",
    tailAnswerVersionId: "prior-answer",
    messages: [
      { role: "USER", messageId: "prior-question", parentMessageId: null },
      { role: "ASSISTANT", messageId: "prior-answer", parentMessageId: "prior-question" },
    ],
    siblings: [{ messageId: "prior-answer" }],
    sourceSummaries: [citation("prior-citation", "prior-answer")],
  });
  const latest = applyStreamEvent(live, { id: "11", event: "delta", data: delta }).state;
  const merged = prependHistory(latest.snapshot, older);
  assert.equal(merged.messages.length, 4);
  assert.equal(merged.messages.at(-1).content, "低通");
  assert.equal(merged.throughSeq, "11");
  assert.equal(merged.tailAnswerVersionId, answerId);
  assert.equal(merged.activeGeneration, latest.snapshot.activeGeneration);
  assert.equal(merged.contextUsage, latest.snapshot.contextUsage);
  assert.deepEqual(merged.siblings, older.siblings);
  assert.deepEqual(merged.sourceSummaries, older.sourceSummaries);
  assert.equal(prependHistory(merged, older), null);
  for (const changes of [
    { sessionId: "different" },
    { historyRevision: "9" },
    { tailAnswerVersionId: "unrelated-answer" },
    { messages: [{ ...older.messages[0], parentMessageId: answerId }, older.messages[1]] },
  ])
    assert.equal(prependHistory(latest.snapshot, { ...older, ...changes }), null);

  const cached = { ...latest, snapshot: merged };
  const refreshed = applyHttpSnapshot(cached, latest.snapshot).state;
  assert.deepEqual(refreshed.snapshot.messages, merged.messages);
  const switched = applyHttpSnapshot(cached, {
    ...latest.snapshot,
    historyRevision: "12",
    tailAnswerVersionId: "other",
    messages: [latest.snapshot.messages[0], { ...latest.snapshot.messages[1], messageId: "other" }],
  }).state;
  assert.equal(switched.snapshot.messages.length, 2);
});

function pagedConversation() {
  const live = streamingConversation();
  live.snapshot.messages[0].parentMessageId = "previous";
  const page = (throughSeq, tokens) =>
    completedSnapshot({
      sessionId: live.snapshot.sessionId,
      historyRevision: live.snapshot.historyRevision,
      throughSeq,
      tailAnswerVersionId: "previous",
      messages: [
        { role: "USER", messageId: "older", parentMessageId: null },
        {
          role: "ASSISTANT",
          messageId: "previous",
          parentMessageId: "older",
          queryTokenUsage: knownUsage(tokens, 1, 0),
        },
      ],
    });
  return { live, page };
}

test("an unloaded usage update overtaking HTTP retries just that page, not later text deltas", async () => {
  const { live, page } = pagedConversation();
  let state = live;
  let reads = 0;
  await readHistoryPage(
    async () => {
      reads++;
      if (reads === 1) {
        state = applyStreamEvent(state, {
          event: "query_usage_updated",
          id: "11",
          data: { answerVersionId: "previous", queryTokenUsage: knownUsage(42, 1, 0) },
        }).state;
        return page("10", 1);
      }
      state = applyStreamEvent(state, { event: "delta", id: "12", data: delta }).state;
      return page("11", 42);
    },
    () => state,
    (next) => {
      state = next;
    },
  );
  assert.equal(reads, 2);
  assert.equal(state.snapshot.messages[1].queryTokenUsage.inputTokens, 42);
  assert.equal(state.watermark, "12");
  assert.equal(state.snapshot.throughSeq, "12");
  assert.equal(state.snapshot.messages.at(-1).content, "低通");
});

test("a reconnect gap evicts cached usage and rejects a pre-gap page without moving the watermark", async () => {
  const { live, page } = pagedConversation();
  const cached = { ...live, snapshot: prependHistory(live.snapshot, page("10", 1)) };
  const tail = { ...live.snapshot, throughSeq: "11" };
  let state = applyStreamEvent(cached, { event: "snapshot", id: "11", data: tail }).state;
  assert.deepEqual(state.snapshot.messages, tail.messages);
  assert.equal(state.historyFloor, "11");
  const read = (fetch) =>
    readHistoryPage(
      fetch,
      () => state,
      (next) => {
        state = next;
      },
    );
  let reads = 0;
  await assert.rejects(
    read(async () => {
      reads++;
      return page("10", 1);
    }),
    /Stale history page/,
  );
  assert.equal(reads, 2);
  assert.equal(state.snapshot.messages.length, 2);
  await read(async () => page("11", 63));
  assert.equal(state.snapshot.messages[1].queryTokenUsage.inputTokens, 63);
  const update = { event: "delta", id: "12", data: delta };
  state = applyStreamEvent(state, update).state;
  state = applyStreamEvent(state, update).state;
  assert.equal(state.snapshot.messages.at(-1).content, "低通");
  assert.equal(state.lastEventId, "12");
});

test("an older page ahead of SSE protects only its answers while the stream catches up", async () => {
  const { live, page } = pagedConversation();
  let state = live;
  await readHistoryPage(
    async () => page("13", 63),
    () => state,
    (next) => {
      state = next;
    },
  );
  assert.equal(state.watermark, "10");
  const usage = (id, answerVersionId, tokens) => {
    state = applyStreamEvent(state, {
      event: "query_usage_updated",
      id,
      data: { answerVersionId, queryTokenUsage: knownUsage(tokens, 1, 0) },
    }).state;
  };
  usage("11", "previous", 42);
  assert.equal(state.snapshot.messages[1].queryTokenUsage.inputTokens, 63);
  assert.equal(state.watermark, "11");
  state = applyHttpSnapshot(state, { ...live.snapshot, throughSeq: "11" }).state;
  usage("12", answerId, 5);
  assert.equal(state.snapshot.messages.at(-1).queryTokenUsage.inputTokens, 5);
  usage("13", "previous", 63);
  assert.equal(state.snapshot.messages[1].queryTokenUsage.inputTokens, 63);
  usage("14", "previous", 81);
  assert.equal(state.snapshot.messages[1].queryTokenUsage.inputTokens, 81);
  assert.equal(state.lastEventId, "14");
});
