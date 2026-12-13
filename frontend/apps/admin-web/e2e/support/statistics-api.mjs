// ST-05 administrator statistics for the admin-web double. One rolling window per request: the
// aggregate groups come from fixed fixtures, and the optional object dimension reads only when the
// query names both a type and a UUID identifier.

import { failure, isFailure, now, ok, requireAdmin } from "./http.mjs";

export const STATISTICS_OBJECT_IDS = {
  course: "c1000000-0000-4000-8000-000000000001",
  section: "c1000000-0000-4000-8000-000000000002",
  material: "c1000000-0000-4000-8000-000000000003",
};

const periodValues = ["7d", "30d"];
const objectTypeValues = ["course", "section", "material"];
const uuidPattern = /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/iu;

// `llm` never depends on the object dimension (ST-05 shares it with the unfiltered ST-06 summary).
const AGGREGATES = {
  "7d": {
    feedback: {
      total: 42,
      pending: 5,
      inProgress: 9,
      replied: 28,
      avgReplySeconds: 5400,
      disputeCount: 3,
      fallbackCount: 2,
    },
    learning: {
      activeStudents: 213,
      courseVisits: 1204,
      sectionVisits: 3876,
      materialVisits: 2540,
      questions: 0,
    },
    llm: {
      prepared: 4,
      calls: 701,
      succeeded: 688,
      failed: 10,
      unknown: 3,
      retried: 9,
      unknownUsage: 3,
      tokensIn: 1240000,
      tokensOut: 310000,
      totalTokens: 1554200,
    },
  },
  "30d": {
    feedback: {
      total: 118,
      pending: 7,
      inProgress: 12,
      replied: 99,
      avgReplySeconds: 198720,
      disputeCount: 8,
      fallbackCount: 5,
    },
    learning: {
      activeStudents: 512,
      courseVisits: 4980,
      sectionVisits: 15230,
      materialVisits: 9880,
      questions: 0,
    },
    llm: {
      prepared: 12,
      calls: 2915,
      succeeded: 2880,
      failed: 22,
      unknown: 13,
      retried: 41,
      unknownUsage: 9,
      tokensIn: 5140000,
      tokensOut: 1280000,
      totalTokens: 6420000,
    },
  },
};

// A course has the widest audience; section and material visits count only their own objects.
const OBJECT_DIMENSION = {
  course: { studentsTotal: 128, visitsInPeriod: 640 },
  section: { studentsTotal: 64, visitsInPeriod: 320 },
  material: { studentsTotal: 96, visitsInPeriod: 160 },
};

/** Returns the usable filters, or undefined when the query names something unusable. */
function validatedQuery(query) {
  const period = query.period ?? "7d";
  if (!periodValues.includes(period)) return undefined;
  const objectType = query.objectType;
  const objectId = query.objectId;
  if (!objectType && !objectId) return { period };
  if (!objectTypeValues.includes(objectType ?? "")) return undefined;
  if (!objectId || !uuidPattern.test(objectId)) return undefined;
  return { period, objectType, objectId };
}

/**
 * The material dimension seeds no reply time and no token usage, so both read as unknown there;
 * every other aggregate keeps the period totals.
 */
function objectDimension(filters) {
  if (!filters.objectType) return null;
  const dimension = OBJECT_DIMENSION[filters.objectType];
  const factor = filters.period === "30d" ? 4 : 1;
  return {
    objectType: filters.objectType,
    objectId: filters.objectId,
    studentsTotal: dimension.studentsTotal,
    visitsInPeriod: dimension.visitsInPeriod * factor,
  };
}

function aggregateView(period, filters) {
  const aggregate = AGGREGATES[period];
  const material = filters.objectType === "material";
  return {
    object: objectDimension(filters),
    feedback: { ...aggregate.feedback, ...(material ? { avgReplySeconds: null } : {}) },
    learning: aggregate.learning,
    llm: material
      ? { ...aggregate.llm, tokensIn: null, tokensOut: null, totalTokens: null }
      : aggregate.llm,
    asOf: now(),
  };
}

export function read(state, request) {
  const admin = requireAdmin(state);
  if (isFailure(admin)) return admin;
  const query = request.query ?? {};
  state.statisticsRequests.push({
    period: query.period ?? "7d",
    objectType: query.objectType ?? null,
    objectId: query.objectId ?? null,
  });
  const filters = validatedQuery(query);
  if (!filters) return failure(400, "INVALID_REQUEST", "统计筛选条件无效。");
  return ok(200, aggregateView(filters.period, filters));
}
