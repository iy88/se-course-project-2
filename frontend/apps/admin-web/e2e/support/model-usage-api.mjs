// Model usage endpoints (ST-06 summary and ST-07 attempts) for the admin-web double.

import { failure, isFailure, ok, paginate, requireAdmin } from "./http.mjs";

export const MODEL_CALL_IDS = {
  embed: "a1000000-0000-4000-8000-000000000001",
  generate: "a1000000-0000-4000-8000-000000000002",
  rerank: "a1000000-0000-4000-8000-000000000003",
  rerankUnknown: "a1000000-0000-4000-8000-000000000008",
  failed: "a1000000-0000-4000-8000-000000000004",
  unknown: "a1000000-0000-4000-8000-000000000005",
  retried: "a1000000-0000-4000-8000-000000000006",
  prepared: "a1000000-0000-4000-8000-000000000007",
};

// The fixed rows cover the three published token cases: generation reports input/output/total,
// embedding and rerank output is not applicable, a supplier-reported zero stays zero, and missing
// usage stays null. The generated rows below fill a second page of the attempts table.
const SAMPLE_MODEL_CALLS = [
  {
    callId: MODEL_CALL_IDS.embed,
    provider: "DashScope",
    model: "qwen3.7-text-embedding-flash",
    operation: "EMBEDDING",
    purpose: "COURSE_INDEX",
    outcome: "SUCCEEDED",
    latencyMs: 240,
    inputCount: 8,
    dimensions: 1024,
    tokensIn: 27,
    totalTokens: 27,
    providerRequestId: "req-embed-0001",
    minutesAgo: 3,
  },
  {
    callId: MODEL_CALL_IDS.generate,
    provider: "DashScope",
    model: "qwen3.8-flash",
    operation: "GENERATION",
    purpose: "SEARCH_QUERY",
    outcome: "SUCCEEDED",
    latencyMs: 520,
    inputCount: 1,
    tokensIn: 22,
    tokensOut: 17,
    totalTokens: 39,
    providerRequestId: "req-generate-0001",
    minutesAgo: 6,
  },
  {
    callId: MODEL_CALL_IDS.rerank,
    provider: "DashScope",
    model: "qwen3.7-text-rerank",
    operation: "RERANK",
    purpose: "SEARCH_QUERY",
    outcome: "SUCCEEDED",
    latencyMs: 180,
    inputCount: 20,
    tokensIn: 0,
    totalTokens: 0,
    providerRequestId: "req-rerank-0001",
    minutesAgo: 9,
  },
  {
    callId: MODEL_CALL_IDS.rerankUnknown,
    provider: "DashScope",
    model: "qwen3.7-text-rerank",
    operation: "RERANK",
    purpose: "SEARCH_QUERY",
    outcome: "UNKNOWN",
    latencyMs: null,
    inputCount: 12,
    minutesAgo: 10,
  },
  {
    callId: MODEL_CALL_IDS.failed,
    provider: "DashScope",
    model: "qwen3.8-flash",
    operation: "GENERATION",
    purpose: "SEARCH_QUERY",
    outcome: "FAILED",
    latencyMs: 30_000,
    inputCount: 1,
    errorCode: "MODEL_TIMEOUT",
    minutesAgo: 12,
  },
  {
    callId: MODEL_CALL_IDS.unknown,
    provider: "DashScope",
    model: "qwen3.7-text-embedding-flash",
    operation: "EMBEDDING",
    purpose: "MATERIAL_INDEX",
    outcome: "UNKNOWN",
    latencyMs: null,
    inputCount: 4,
    minutesAgo: 15,
  },
  {
    callId: MODEL_CALL_IDS.retried,
    provider: "DashScope",
    model: "qwen3.7-text-embedding-flash",
    operation: "EMBEDDING",
    purpose: "COURSE_INDEX",
    outcome: "SUCCEEDED",
    latencyMs: 260,
    inputCount: 8,
    dimensions: 1024,
    tokensIn: 27,
    totalTokens: 27,
    providerRequestId: "req-embed-0002",
    retryOfCallId: MODEL_CALL_IDS.embed,
    minutesAgo: 18,
  },
  {
    callId: MODEL_CALL_IDS.prepared,
    provider: "DashScope",
    model: "qwen3.7-text-embedding-flash",
    operation: "EMBEDDING",
    purpose: "COURSE_INDEX",
    outcome: "PREPARED",
    latencyMs: null,
    inputCount: 6,
    minutesAgo: 21,
  },
];

const GENERATED_MODEL_CALL_COUNT = 18;

function minutesAgoIso(minutes) {
  return new Date(Date.now() - minutes * 60_000).toISOString();
}

function modelCall(seed) {
  const { minutesAgo, ...row } = seed;
  const startedAt = minutesAgoIso(minutesAgo);
  return {
    latencyMs: 200,
    inputCount: 1,
    dimensions: null,
    tokensIn: null,
    tokensOut: null,
    totalTokens: null,
    providerRequestId: null,
    errorCode: null,
    retryOfCallId: null,
    sentAt: row.outcome === "PREPARED" ? null : startedAt,
    endedAt:
      row.latencyMs == null ? null : new Date(Date.parse(startedAt) + row.latencyMs).toISOString(),
    cacheHitInputTokens: null,
    ...row,
    startedAt,
  };
}

export function seedModelCalls() {
  const rows = SAMPLE_MODEL_CALLS.map(modelCall);
  for (let index = 0; index < GENERATED_MODEL_CALL_COUNT; index += 1) {
    rows.push(
      modelCall({
        callId: `a2000000-0000-4000-8000-${String(index).padStart(12, "0")}`,
        provider: "DashScope",
        model: "qwen3.7-text-embedding-flash",
        operation: "EMBEDDING",
        purpose: "MATERIAL_INDEX",
        outcome: "SUCCEEDED",
        latencyMs: 210,
        inputCount: 3,
        dimensions: 1024,
        tokensIn: 30,
        totalTokens: 30,
        providerRequestId: `req-embed-batch-${String(index).padStart(2, "0")}`,
        minutesAgo: 24 + index * 2,
      }),
    );
  }
  return rows;
}

function windowOf(query) {
  const from = Date.parse(query.from ?? "");
  const to = Date.parse(query.to ?? "");
  return Number.isNaN(from) || Number.isNaN(to) || from >= to ? undefined : { from, to };
}

function filterModelCalls(rows, query) {
  const window = windowOf(query);
  if (!window) return undefined;
  return rows.filter((row) => {
    const startedAt = Date.parse(row.startedAt);
    if (!(startedAt >= window.from && startedAt < window.to)) return false;
    if (query.provider && row.provider !== query.provider) return false;
    if (query.model && row.model !== query.model) return false;
    if (query.purpose && row.purpose !== query.purpose) return false;
    if (query.outcome && row.outcome !== query.outcome) return false;
    return true;
  });
}

/** Only confirmed dispatches contribute usage; the remaining rows have separate counters. */
function usageTotals(rows) {
  const sent = rows.filter((row) => row.sentAt != null);
  const prepared = rows.filter((row) => row.outcome === "PREPARED").length;
  const terminal = sent.filter((row) => row.outcome !== "PREPARED");
  const sumOf = (key) => {
    const applies = (row) =>
      (key !== "tokensOut" && key !== "cacheHitInputTokens") || row.operation === "GENERATION";
    if (!sent.some(applies)) return 0;
    let total = null;
    for (const row of terminal.filter(applies)) {
      if (row[key] == null) continue;
      total = (total ?? 0) + row[key];
    }
    return total;
  };
  return {
    prepared,
    authorizedUnsentCount: rows.filter((row) => row.sentAt == null && row.outcome !== "PREPARED")
      .length,
    calls: sent.length,
    succeeded: sent.filter((row) => row.outcome === "SUCCEEDED").length,
    failed: sent.filter((row) => row.outcome === "FAILED").length,
    unknown: sent.filter((row) => row.outcome === "UNKNOWN").length,
    retried: sent.filter((row) => row.retryOfCallId !== null).length,
    tokensIn: sumOf("tokensIn"),
    tokensOut: sumOf("tokensOut"),
    cacheHitInputTokens: sumOf("cacheHitInputTokens"),
    totalTokens: sumOf("totalTokens"),
    unknownUsage: terminal.filter(
      (row) =>
        row.totalTokens === null ||
        row.tokensIn === null ||
        (row.operation === "GENERATION" &&
          (row.tokensOut === null || row.cacheHitInputTokens === null)),
    ).length,
  };
}

function byModelRows(rows) {
  const groups = new Map();
  for (const row of rows) {
    const key = `${row.provider}\u0000${row.model}`;
    const bucket = groups.get(key) ?? [];
    bucket.push(row);
    groups.set(key, bucket);
  }
  return [...groups.values()]
    .map((bucket) => ({
      provider: bucket[0].provider,
      model: bucket[0].model,
      ...usageTotals(bucket),
    }))
    .sort(
      (left, right) =>
        left.model.localeCompare(right.model) || left.provider.localeCompare(right.provider),
    );
}

export function summary(state, request) {
  const admin = requireAdmin(state);
  if (isFailure(admin)) return admin;
  const rows = filterModelCalls(state.modelCalls, request.query ?? {});
  if (!rows) return failure(400, "INVALID_REQUEST", "时间窗无效。");
  const includeDaily =
    request.query?.includeDaily === true || request.query?.includeDaily === "true";
  return ok(200, {
    ...usageTotals(rows),
    byModel: byModelRows(rows),
    // Seeded calls are placed relative to the real clock, so the read time must be real too.
    asOf: new Date().toISOString(),
    ...(includeDaily ? { daily: dailyUsage(rows, request.query ?? {}) } : {}),
  });
}

const dayMs = 86_400_000;
const businessDayFormat = new Intl.DateTimeFormat("en-CA", {
  timeZone: "Asia/Shanghai",
  year: "numeric",
  month: "2-digit",
  day: "2-digit",
});

function businessDayKey(value) {
  const parts = {};
  for (const part of businessDayFormat.formatToParts(new Date(value))) {
    parts[part.type] = part.value;
  }
  return `${parts.year}-${parts.month}-${parts.day}`;
}

/** One bucket per rolling hour or Asia/Shanghai day that has a call, clipped to the requested half-open window. */
function dailyUsage(rows, query) {
  const window = windowOf(query);
  if (!window) return [];
  const hourly = window.to - window.from === dayMs;
  const byDay = new Map();
  for (const row of rows) {
    const day = hourly
      ? new Date(
          window.from + Math.floor((Date.parse(row.startedAt) - window.from) / 3600000) * 3600000,
        ).toISOString()
      : businessDayKey(row.startedAt);
    const list = byDay.get(day) ?? [];
    list.push(row);
    byDay.set(day, list);
  }
  return [...byDay.entries()]
    .sort(([left], [right]) => left.localeCompare(right))
    .map(([day, list]) => {
      const start = hourly ? Date.parse(day) : Date.parse(`${day}T00:00:00+08:00`);
      const end = start + (hourly ? 3600000 : dayMs);
      return {
        bucketFrom: new Date(Math.max(window.from, start)).toISOString(),
        bucketTo: new Date(Math.min(window.to, end)).toISOString(),
        ...usageTotals(list),
      };
    });
}

export function list(state, request) {
  const admin = requireAdmin(state);
  if (isFailure(admin)) return admin;
  const rows = filterModelCalls(state.modelCalls, request.query ?? {});
  if (!rows) return failure(400, "INVALID_REQUEST", "时间窗无效。");
  const sorted = [...rows].sort(
    (left, right) =>
      right.startedAt.localeCompare(left.startedAt) || right.callId.localeCompare(left.callId),
  );
  const page = paginate(sorted, request.query ?? {});
  return ok(200, {
    ...page,
    hasNext: page.page * page.size < page.total,
    asOf: new Date().toISOString(),
  });
}
