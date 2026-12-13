// Statistics doubles for the admin-web preview: one overview read, one correction read, and one
// single-object read. Every response carries UTC daily buckets so the pages can draw real history.

import { failure, isFailure, now, ok, requireAdmin } from "./http.mjs";

export const STATISTICS_OBJECT_IDS = {
  course: "c1000000-0000-4000-8000-000000000001",
  section: "c1000000-0000-4000-8000-000000000002",
  material: "c1000000-0000-4000-8000-000000000003",
  missing: "c1000000-0000-4000-8000-0000000000ff",
};

const periodValues = ["7d", "30d"];
const objectTypeValues = ["course", "section", "material"];
const uuidPattern = /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/iu;

const PERIOD_DAYS = { "7d": 7, "30d": 30 };

const LEARNING = {
  "7d": { activeStudents: 213, courseVisits: 1204, sectionVisits: 3876, materialVisits: 2540 },
  "30d": { activeStudents: 512, courseVisits: 4980, sectionVisits: 15230, materialVisits: 9880 },
};

const FEEDBACK = {
  "7d": {
    total: 42,
    pending: 5,
    inProgress: 9,
    replied: 28,
    avgReplySeconds: 5400,
    disputeCount: 3,
    fallbackCount: 2,
  },
  "30d": {
    total: 118,
    pending: 7,
    inProgress: 12,
    replied: 99,
    avgReplySeconds: null,
    disputeCount: 8,
    fallbackCount: 5,
  },
};

const OBJECT_DIMENSION = {
  course: { studentsTotal: 128, visitsInPeriod: 640 },
  section: { studentsTotal: 64, visitsInPeriod: 320 },
  material: { studentsTotal: 96, visitsInPeriod: 160 },
};

function dayStart(offset) {
  const date = new Date(Date.now() - offset * 86_400_000);
  return new Date(
    Date.UTC(date.getUTCFullYear(), date.getUTCMonth(), date.getUTCDate()),
  ).toISOString();
}

function bucket(offset, values) {
  return { bucketFrom: dayStart(offset + 1), bucketTo: dayStart(offset), ...values };
}

function dailyBuckets(period, builder) {
  const days = PERIOD_DAYS[period];
  return Array.from({ length: days }, (_, index) => bucket(index, builder(index)));
}

function record(state, request) {
  const query = request.query ?? {};
  state.statisticsRequests.push({
    period: query.period ?? "7d",
    objectType: query.objectType ?? null,
    objectId: query.objectId ?? null,
  });
}

function periodOf(query) {
  const period = query.period ?? "7d";
  return periodValues.includes(period) ? period : undefined;
}

/** Platform learning totals plus UTC daily activity. */
export function learning(state, request) {
  const admin = requireAdmin(state);
  if (isFailure(admin)) return admin;
  record(state, request);
  const period = periodOf(request.query ?? {});
  if (!period) return failure(400, "INVALID_REQUEST", "统计筛选条件无效。");
  const days = PERIOD_DAYS[period];
  return ok(200, {
    ...LEARNING[period],
    from: dayStart(days),
    to: dayStart(0),
    asOf: now(),
    daily: dailyBuckets(period, (index) => ({
      activeStudents: 20 + index,
      courseVisits: 60 + index * 3,
      sectionVisits: 120 + index * 5,
      materialVisits: 40 + index * 2,
    })),
  });
}

/** Correction metrics plus UTC daily submissions and replies. */
export function feedback(state, request) {
  const admin = requireAdmin(state);
  if (isFailure(admin)) return admin;
  record(state, request);
  const period = periodOf(request.query ?? {});
  if (!period) return failure(400, "INVALID_REQUEST", "统计筛选条件无效。");
  const days = PERIOD_DAYS[period];
  return ok(200, {
    ...FEEDBACK[period],
    from: dayStart(days),
    to: dayStart(0),
    asOf: now(),
    daily: dailyBuckets(period, (index) => ({
      submitted: (index % 4) + 1,
      replied: index % 3,
    })),
  });
}

/** One object's cumulative reach and UTC daily visits. */
export function objects(state, request) {
  const admin = requireAdmin(state);
  if (isFailure(admin)) return admin;
  record(state, request);
  const query = request.query ?? {};
  const period = periodOf(query);
  if (
    !period ||
    !objectTypeValues.includes(query.objectType ?? "") ||
    !uuidPattern.test(query.objectId ?? "")
  ) {
    return failure(400, "INVALID_REQUEST", "统计筛选条件无效。");
  }
  if (query.objectId === STATISTICS_OBJECT_IDS.missing) {
    return failure(404, "STATISTICS_OBJECT_NOT_FOUND", "对象不存在或不可见。");
  }
  const dimension = OBJECT_DIMENSION[query.objectType];
  const factor = period === "30d" ? 4 : 1;
  return ok(200, {
    objectType: query.objectType,
    objectId: query.objectId,
    studentsTotal: dimension.studentsTotal,
    visitsInPeriod: dimension.visitsInPeriod * factor,
    from: dayStart(PERIOD_DAYS[period]),
    to: dayStart(0),
    asOf: now(),
    daily: dailyBuckets(period, (index) => ({ visits: 10 + index * 2 })),
  });
}
