import { READING_IDS } from "./fake-reading-api.mjs";

export function learningRecordsFixture() {
  return {
    courses: [
      {
        courseId: READING_IDS.courseId,
        title: "数据结构示例课",
        visitedAt: "2026-12-15T12:00:00Z",
        sections: [
          {
            sectionId: READING_IDS.sections.start,
            title: "1.1 准备开始",
            visitedAt: "2026-12-14T10:00:00Z",
          },
          {
            sectionId: READING_IDS.sections.concept,
            title: "1.2 第一个概念",
            visitedAt: "2026-12-15T10:00:00Z",
          },
        ],
        materials: [
          {
            materialId: "eeeeeeee-eeee-4eee-8eee-000000000004",
            title: "概念速查.pdf",
            sectionId: READING_IDS.sections.concept,
            visitedAt: "2026-12-15T11:00:00Z",
          },
        ],
        questions: [],
      },
    ],
    uncategorizedMaterials: [
      {
        materialId: "eeeeeeee-eeee-4eee-8eee-000000000005",
        title: "公开学习资料.pdf",
        visitedAt: "2026-12-15T13:00:00Z",
        source: "PUBLIC_LINK",
      },
    ],
    uncategorizedQuestions: [],
  };
}

export function createLearningRecordsDouble(records = learningRecordsFixture()) {
  const state = { records, failure: null, requests: [] };
  let nextGate;
  return {
    state,
    holdNext() {
      let release;
      nextGate = {
        records: state.records,
        promise: new Promise((resolve) => {
          release = resolve;
        }),
      };
      return () => {
        nextGate = undefined;
        release();
      };
    },
    async attach(page) {
      await page.route("**/api/v1/me/learning-records", async (route) => {
        const response = structuredClone(state.records);
        const failure = state.failure;
        const gate = nextGate?.records === state.records ? nextGate.promise : undefined;
        state.requests.push(route.request().url());
        await gate;
        await route.fulfill(
          failure
            ? { status: failure, json: { code: "STATISTICS_UNAVAILABLE", message: "暂不可用。" } }
            : { json: response },
        );
      });
    },
  };
}
