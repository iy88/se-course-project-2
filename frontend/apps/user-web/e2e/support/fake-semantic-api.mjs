import { READING_IDS } from "./fake-reading-api.mjs";

const syntheticId = (value) => `412c81b9-dfd1-4364-9deb-${String(value).padStart(12, "0")}`;
const projection = syntheticId(99);
const computedAt = "2026-12-21T08:30:00Z";
const minimumSimilarity = 0.65;
const courseTitles = [
  "数据结构示例课",
  "数据库系统",
  "操作系统",
  "计算机网络",
  "算法设计",
  "软件工程",
  "离散数学",
  "并行计算",
];
const intros = [
  "掌握数据组织与基础算法。",
  "理解存储、索引和可靠事务。",
  "理解进程、内存与并发。",
  "从连接和传输理解网络协议。",
  "比较查找、排序与最短路径算法。",
  "练习模块化设计、测试与协作。",
  "学习集合、关系和图论。",
  "分析任务划分与并行效率。",
];

export const courses = courseTitles.map((title, index) => {
  const courseId = index === 0 ? READING_IDS.courseId : syntheticId(index);
  return {
    nodeKey: `COURSE:${courseId}`,
    nodeType: "COURSE",
    category:
      index === 7
        ? null
        : {
            categoryId: syntheticId(60 + (index % 3)),
            name: ["算法与数据结构", "数据库系统", "计算机系统"][index % 3],
          },
    courseId,
    sectionId: null,
    chapterId: null,
    contentId: index === 0 ? READING_IDS.contentId : syntheticId(100 + index),
    title,
    courseTitle: title,
    chapterTitle: null,
  };
});

function section(course, sectionId, chapterId, chapterTitle, title) {
  return {
    ...course,
    nodeKey: `SECTION:${course.courseId}:${sectionId}`,
    nodeType: "SECTION",
    sectionId,
    chapterId,
    chapterTitle,
    title,
  };
}

const [reading, database, os, networks, algorithms, software, math, parallel] = courses;
export const sections = [
  section(
    reading,
    READING_IDS.sections.start,
    READING_IDS.chapters.first,
    "第 1 章 基础",
    "1.1 准备开始",
  ),
  section(
    reading,
    READING_IDS.sections.concept,
    READING_IDS.chapters.first,
    "第 1 章 基础",
    "1.2 第一个概念",
  ),
  section(
    reading,
    READING_IDS.sections.advanced,
    READING_IDS.chapters.second,
    "第 2 章 进阶",
    "2.1 跨章进阶",
  ),
  section(
    reading,
    READING_IDS.sections.appendix,
    READING_IDS.chapters.second,
    "第 2 章 进阶",
    "2.2 附录",
  ),
  section(database, syntheticId(31), syntheticId(51), "索引与查询", "B 树与索引"),
  section(database, syntheticId(32), syntheticId(51), "索引与查询", "查询执行计划"),
  section(database, syntheticId(33), syntheticId(52), "事务处理", "事务隔离"),
  section(os, syntheticId(34), syntheticId(53), "并发管理", "并发与互斥"),
  section(algorithms, syntheticId(35), syntheticId(54), "图算法", "最短路径"),
];

function edge(left, right, edgeType, similarity = null) {
  const [source, target] = [left.nodeKey, right.nodeKey].sort();
  return { source, target, edgeType, similarity };
}

const globalEdges = [
  [reading, database, 0.91],
  [reading, algorithms, 0.89],
  [reading, math, 0.84],
  [reading, os, 0.79],
  [database, os, 0.83],
  [os, networks, 0.82],
  [os, parallel, 0.89],
  [software, networks, 0.8],
  [algorithms, math, 0.92],
  [parallel, algorithms, 0.72],
].map(([left, right, score]) => edge(left, right, "COURSE_SIMILARITY", score));
const localEdges = [
  edge(sections[0], sections[1], "SECTION_LOCAL_SIMILARITY", 0.95),
  edge(sections[1], sections[2], "SECTION_LOCAL_SIMILARITY", 0.84),
  edge(sections[2], sections[3], "SECTION_LOCAL_SIMILARITY", 0.78),
  edge(sections[4], sections[5], "SECTION_LOCAL_SIMILARITY", 0.85),
  edge(sections[5], sections[6], "SECTION_LOCAL_SIMILARITY", 0.68),
];
const crossEdges = [
  edge(sections[1], sections[4], "SECTION_CROSS_SIMILARITY", 0.93),
  edge(sections[2], sections[7], "SECTION_CROSS_SIMILARITY", 0.82),
  edge(sections[2], sections[8], "SECTION_CROSS_SIMILARITY", 0.79),
  edge(sections[0], sections[4], "SECTION_CROSS_SIMILARITY", 0.68),
];
const memberships = sections.map((node) =>
  edge(
    courses.find((course) => course.courseId === node.courseId),
    node,
    "COURSE_MEMBERSHIP",
  ),
);
const allEdges = [...localEdges, ...crossEdges, ...memberships];

function graph(nodes, edges, fields = {}) {
  const keys = new Set(nodes.map((node) => node.nodeKey));
  return {
    networkAvailability: "READY",
    projectionId: projection,
    computedAt,
    minimumSimilarity,
    nodes,
    edges: edges.filter((relation) => keys.has(relation.source) && keys.has(relation.target)),
    nextCursor: null,
    ...fields,
  };
}

function recommendations(availability) {
  return {
    recommendationAvailability: availability,
    computedAt: availability === "EMPTY" ? null : computedAt,
    items:
      availability === "EMPTY"
        ? []
        : courses.slice(1, 5).map((node, index) => ({
            courseId: node.courseId,
            name: node.title,
            intro: intros[index + 1],
            category: { categoryId: syntheticId(61), name: "计算机科学" },
            tagIds: [],
            cover: null,
            accessSummary: { studentCount: 18 + index * 9 },
            rank: index + 1,
            reason:
              index === 3
                ? null
                : {
                    reasonType: "RELATED_RECENT_SECTION",
                    courseId: reading.courseId,
                    sectionId: sections[index].sectionId,
                    title: sections[index].title,
                  },
          })),
  };
}

function graphResponse(url, state) {
  const fields = {
    networkAvailability: state.graphAvailability,
    projectionId: state.projection,
  };
  const courseId = /\/courses\/([^/]+)/u.exec(url.pathname)?.[1];
  if (!courseId) {
    const cursor = url.searchParams.get("cursor");
    const visible = state.withPagination
      ? cursor
        ? courses.slice(6)
        : courses.slice(0, 6)
      : courses;
    const nextCursor = state.withPagination && !cursor ? "second-page" : null;
    return graph(visible, globalEdges, { ...fields, nextCursor });
  }
  const own = sections.filter((node) => node.courseId === courseId);
  const focus = url.searchParams.get("focusSectionId");
  const focusKey = own.find((node) => node.sectionId === focus)?.nodeKey;
  const relations =
    url.searchParams.get("includeCrossCourse") === "true"
      ? [...localEdges, ...crossEdges]
      : localEdges;
  const neighbors = relations
    .filter((relation) => !focus || relation.source === focusKey || relation.target === focusKey)
    .filter((relation) =>
      own.some((node) => relation.source === node.nodeKey || relation.target === node.nodeKey),
    );
  const neighborKeys = new Set(neighbors.flatMap(({ source, target }) => [source, target]));
  const visibleSections = sections.filter(
    (node) => node.courseId === courseId || neighborKeys.has(node.nodeKey),
  );
  const visibleCourses = courses.filter(
    (node) =>
      node.courseId === courseId || visibleSections.some((item) => item.courseId === node.courseId),
  );
  return graph([...visibleCourses, ...visibleSections], allEdges, fields);
}

export function createSemanticDouble() {
  const state = {
    availability: "READY",
    graphAvailability: "READY",
    emptyGraph: false,
    failRecommendation: false,
    failGraph: 0,
    changedOnExpand: false,
    withPagination: false,
    projection,
    requests: [],
  };

  return {
    state,
    async attach(page) {
      await page.route(/\/api\/v1\/me\/recommendations(?:\?.*)?$/u, async (route) => {
        state.requests.push({
          method: route.request().method(),
          url: new URL(route.request().url()),
        });
        return state.failRecommendation
          ? route.fulfill({ status: 503, json: { code: "SEMANTIC_UNAVAILABLE" } })
          : route.fulfill({ json: recommendations(state.availability) });
      });
      await page.route(
        /\/api\/v1\/(?:courses\/[^/]+\/)?semantic-network(?:\/nodes)?(?:\?.*)?$/u,
        async (route) => {
          const url = new URL(route.request().url());
          state.requests.push({ method: route.request().method(), url });
          if (url.pathname.endsWith("/nodes")) {
            const keyword = url.searchParams.get("q");
            return route.fulfill({
              json: {
                items: [...courses, ...sections].filter((node) => node.title.includes(keyword)),
                nextCursor: null,
              },
            });
          }
          if (state.failGraph)
            return route.fulfill({
              status: state.failGraph,
              json: { code: "SEMANTIC_UNAVAILABLE" },
            });
          const projectionId = url.searchParams.get("projectionId");
          if (projectionId && state.changedOnExpand) {
            state.changedOnExpand = false;
            state.projection = syntheticId(98);
            return route.fulfill({ status: 409, json: { code: "SEMANTIC_PROJECTION_CHANGED" } });
          }
          if (state.emptyGraph || state.graphAvailability === "EMPTY") {
            return route.fulfill({
              json: graph([], [], {
                networkAvailability: state.graphAvailability,
                projectionId: null,
                computedAt: null,
              }),
            });
          }
          return route.fulfill({ json: graphResponse(url, state) });
        },
      );
    },
  };
}
