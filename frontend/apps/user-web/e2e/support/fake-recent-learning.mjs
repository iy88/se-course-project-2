import { READING_IDS } from "./fake-reading-api.mjs";

export const RECENT_IDS = {
  conceptMaterial: "eeeeeeee-eeee-4eee-8eee-000000000004",
  routeMaterial: "eeeeeeee-eeee-4eee-8eee-000000000005",
  previousCourse: "aaaaaaaa-aaaa-4aaa-8aaa-000000000002",
  previousMaterial: "eeeeeeee-eeee-4eee-8eee-000000000006",
};

export function recentCoursesFixture() {
  return {
    items: [
      {
        courseId: READING_IDS.courseId,
        title: "数据结构示例课",
        cover: `/api/v1/public/course-covers/${READING_IDS.courseId}`,
        visitedAt: "2026-12-15T12:00:00Z",
        resumeSection: {
          sectionId: READING_IDS.sections.concept,
          title: "1.2 第一个概念",
          visitedAt: "2026-12-15T10:00:00Z",
        },
        visitedSectionIds: [READING_IDS.sections.start, READING_IDS.sections.concept],
      },
    ],
  };
}

export async function attachCourseWithoutSectionHistory(page) {
  const { items } = recentCoursesFixture();
  const course = { ...items[0], resumeSection: null, visitedSectionIds: [] };
  await page.route("**/api/v1/me/recent-courses", (route) =>
    route.fulfill({ json: { items: [course] } }),
  );
}

export function recentBrowsingFixture() {
  return {
    asOf: "2026-12-15T13:00:00Z",
    items: [
      {
        date: "2026-12-15",
        period: "TODAY",
        items: [
          {
            itemType: "COURSE",
            courseId: READING_IDS.courseId,
            title: "数据结构示例课",
            cover: `/api/v1/public/course-covers/${READING_IDS.courseId}`,
            visitedAt: "2026-12-15T12:00:00Z",
            section: {
              sectionId: READING_IDS.sections.concept,
              title: "1.2 第一个概念",
              visitedAt: "2026-12-15T10:00:00Z",
            },
            material: {
              materialId: RECENT_IDS.conceptMaterial,
              title: "概念速查.pdf",
              visitedAt: "2026-12-15T11:00:00Z",
            },
          },
          {
            itemType: "COURSE",
            courseId: "aaaaaaaa-aaaa-4aaa-8aaa-000000000008",
            title: "步行路线",
            cover: null,
            visitedAt: "2026-12-15T13:00:00Z",
            section: null,
            material: {
              materialId: RECENT_IDS.routeMaterial,
              title: "步行路线讲义.pdf",
              visitedAt: "2026-12-15T13:00:00Z",
            },
          },
        ],
      },
      {
        date: "2026-12-14",
        period: "YESTERDAY",
        items: [
          {
            itemType: "COURSE",
            courseId: RECENT_IDS.previousCourse,
            title: "昨天的课程",
            cover: null,
            visitedAt: "2026-12-14T08:00:00Z",
            section: null,
            material: null,
          },
        ],
      },
      {
        date: "2026-12-12",
        period: "LAST_WEEK",
        items: [
          {
            itemType: "COURSE",
            courseId: "aaaaaaaa-aaaa-4aaa-8aaa-000000000009",
            title: "上周的课程",
            cover: null,
            visitedAt: "2026-12-12T08:00:00Z",
            section: null,
            material: {
              materialId: RECENT_IDS.previousMaterial,
              title: "上周资料.pdf",
              visitedAt: "2026-12-12T08:00:00Z",
            },
          },
        ],
      },
    ],
    nextCursor: null,
  };
}

export function recentBrowsingPagesFixture() {
  const full = recentBrowsingFixture();
  const [today, yesterday, lastWeek] = full.items;
  return [
    {
      asOf: full.asOf,
      items: [
        {
          ...today,
          items: [today.items[0]],
        },
      ],
    },
    {
      asOf: full.asOf,
      items: [
        {
          ...today,
          items: [today.items[1]],
        },
        yesterday,
        lastWeek,
      ],
    },
  ];
}

export function createRecentLearningDouble({
  courses = recentCoursesFixture(),
  browsing = recentBrowsingFixture(),
} = {}) {
  const state = {
    courses,
    browsing,
    coursesFailure: null,
    browsingFailure: null,
    hold: null,
    requests: [],
  };

  function holdNext(target = "all") {
    let release;
    const promise = new Promise((resolve) => {
      release = resolve;
    });
    state.hold = { target, promise };
    return () => {
      if (state.hold?.promise === promise) state.hold = null;
      release();
    };
  }

  function browsingPage(cursor) {
    if (!Array.isArray(state.browsing)) return state.browsing;
    const index = cursor ? Number(cursor.replace("page-", "")) : 0;
    const safeIndex = Number.isSafeInteger(index) && index >= 0 ? index : 0;
    const page = state.browsing[safeIndex] ?? state.browsing[0];
    const nextCursor = safeIndex + 1 < state.browsing.length ? `page-${safeIndex + 1}` : null;
    return { ...page, nextCursor: page.nextCursor === undefined ? nextCursor : page.nextCursor };
  }

  async function waitForGate(kind) {
    const gate = state.hold;
    if (!gate || (gate.target !== "all" && gate.target !== kind)) return;
    await gate.promise;
  }

  function failure(route, status) {
    return route.fulfill({
      status,
      json: { code: "STATISTICS_UNAVAILABLE", message: "暂不可用。" },
    });
  }

  return {
    state,
    holdNext,
    async attach(page) {
      await page.route(/\/api\/v1\/me\/recent-courses(?:\?.*)?$/u, async (route) => {
        state.requests.push(route.request().url());
        await waitForGate("courses");
        if (state.coursesFailure) return failure(route, state.coursesFailure);
        return route.fulfill({ json: structuredClone(state.courses) });
      });
      await page.route(/\/api\/v1\/me\/recent-browsing(?:\?.*)?$/u, async (route) => {
        const url = new URL(route.request().url());
        const cursor = url.searchParams.get("cursor");
        state.requests.push(url.pathname + url.search);
        await waitForGate("browsing");
        if (state.browsingFailure) return failure(route, state.browsingFailure);
        return route.fulfill({ json: structuredClone(browsingPage(cursor)) });
      });
    },
  };
}
