// Statistics doubles for the admin-web preview: one overview read, one correction read, and one
// single-object read. Every response carries Asia/Shanghai fact-day buckets clipped to its window.

import { failure, isFailure, now, ok, requireAdmin } from "./http.mjs";

export const STATISTICS_OBJECT_IDS = {
  course: "c1000000-0000-4000-8000-000000000001",
  section: "c1000000-0000-4000-8000-000000000002",
  material: "c1000000-0000-4000-8000-000000000003",
  missing: "c1000000-0000-4000-8000-0000000000ff",
};

const periodValues = ["24h", "7d", "30d"];
const objectTypeValues = ["course", "section", "material"];
const uuidPattern = /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/iu;

const PERIOD_DAYS = { "24h": 1, "7d": 7, "30d": 30 };

const LEARNING = {
  "24h": { activeStudents: 9, courseVisits: 26, sectionVisits: 30, materialVisits: 21 },
  "7d": { activeStudents: 213, courseVisits: 1204, sectionVisits: 3876, materialVisits: 2540 },
  "30d": { activeStudents: 512, courseVisits: 4980, sectionVisits: 15230, materialVisits: 9880 },
};

const FEEDBACK = {
  "24h": {
    total: 5,
    pending: 1,
    inProgress: 0,
    replied: 4,
    avgReplySeconds: 1800,
    disputeCount: 0,
    fallbackCount: 0,
  },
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

const COURSE_CATALOG = [
  {
    courseId: STATISTICS_OBJECT_IDS.course,
    name: "数据结构示例课",
    intro: "用于验证统计对象选择的课程。",
    category: null,
    tagIds: [],
    cover: null,
  },
];

const COURSE_DETAIL = {
  courseId: STATISTICS_OBJECT_IDS.course,
  contentId: "bbbbbbbb-bbbb-4bbb-8bbb-000000000001",
  name: "数据结构示例课",
  intro: "用于验证统计对象选择的课程。",
  chapters: [
    {
      chapterId: "cccccccc-cccc-4ccc-8ccc-000000000001",
      title: "第 1 章 基础",
      seq: 1,
      sections: [{ sectionId: STATISTICS_OBJECT_IDS.section, title: "1.2 第一个概念", seq: 2 }],
    },
  ],
  materials: [
    {
      materialId: STATISTICS_OBJECT_IDS.material,
      materialName: "示例讲义.pdf",
      materialType: "PDF",
      targetType: "COURSE",
    },
  ],
};

const MATERIAL_CATALOG = [
  {
    materialId: STATISTICS_OBJECT_IDS.material,
    name: "示例讲义.pdf",
    versionId: "dddddddd-dddd-4ddd-8ddd-000000000003",
    versionStatus: "AVAILABLE",
    activeVersionId: "dddddddd-dddd-4ddd-8ddd-000000000003",
    updatedAt: now(),
  },
];

function dayStart(offset) {
  const dayMs = 86_400_000;
  const offsetMs = 8 * 60 * 60 * 1000;
  const todayStart = Math.floor((Date.now() + offsetMs) / dayMs) * dayMs - offsetMs;
  return new Date(todayStart - offset * dayMs).toISOString().replace(".000Z", "Z");
}

function bucket(offset, values) {
  return { bucketFrom: dayStart(offset + 1), bucketTo: dayStart(offset), ...values };
}

function dailyBuckets(period, builder) {
  if (period === "24h") {
    const start = Date.parse(dayStart(1));
    return [0, 2, 23].map((index) => ({
      bucketFrom: new Date(start + index * 3600000).toISOString(),
      bucketTo: new Date(start + (index + 1) * 3600000).toISOString(),
      ...builder(index),
    }));
  }
  const days = PERIOD_DAYS[period];
  return Array.from({ length: days }, (_, index) => bucket(days - 1 - index, builder(index)));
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

/** Platform learning totals plus Asia/Shanghai fact-day activity. */
export function learning(state, request) {
  const admin = requireAdmin(state);
  if (isFailure(admin)) return admin;
  record(state, request);
  const period = periodOf(request.query ?? {});
  if (!period) return failure(400, "INVALID_REQUEST", "统计筛选条件无效。");
  const days = PERIOD_DAYS[period];
  return ok(200, {
    ...LEARNING[period],
    questionCount: (days * (days - 1)) / 2,
    from: dayStart(days),
    to: dayStart(0),
    asOf: now(),
    daily: dailyBuckets(period, (index) => ({
      activeStudents: 20 + index,
      questionCount: index,
      courseVisits: 60 + index * 3,
      sectionVisits: 120 + index * 5,
      materialVisits: 40 + index * 2,
    })),
  });
}

/** Correction metrics plus Asia/Shanghai fact-day submissions and replies. */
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

/** One object's cumulative reach and Asia/Shanghai fact-day visits. */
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

/** Real course names for the statistics object selector. */
export function courseCatalog(state) {
  const admin = requireAdmin(state);
  if (isFailure(admin)) return admin;
  return ok(200, {
    items: COURSE_CATALOG,
    page: 1,
    size: 100,
    total: COURSE_CATALOG.length,
    hasNext: false,
  });
}

/** Course detail supplies the real section and bound-material names. */
export function courseDetail(state, _request, match) {
  const admin = requireAdmin(state);
  if (isFailure(admin)) return admin;
  if (match[0] !== STATISTICS_OBJECT_IDS.course) {
    return failure(404, "COURSE_NOT_FOUND", "课程不存在或不可见。");
  }
  return ok(200, COURSE_DETAIL);
}

/** Material names for the statistics object selector. */
export function materialCatalog(state) {
  const admin = requireAdmin(state);
  if (isFailure(admin)) return admin;
  return ok(200, { items: MATERIAL_CATALOG, page: 1, size: 100, total: MATERIAL_CATALOG.length });
}

/** Resolves the name of a material entry linked directly to the statistics page. */
export function materialDetail(state, _request, match) {
  const admin = requireAdmin(state);
  if (isFailure(admin)) return admin;
  if (match[0] !== STATISTICS_OBJECT_IDS.material) {
    return failure(404, "MATERIAL_NOT_FOUND", "资料不存在或不可见。");
  }
  return ok(200, {
    materialId: STATISTICS_OBJECT_IDS.material,
    name: "示例讲义.pdf",
    maintainer: null,
    restrictNewBinding: false,
    currentAvailableVersionId: "dddddddd-dddd-4ddd-8ddd-000000000003",
    versions: [],
    openTakedownRequest: null,
  });
}
