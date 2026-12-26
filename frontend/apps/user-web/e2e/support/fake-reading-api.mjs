// Same-origin test double for the I02-04 reading endpoints: course detail, outline, C-04 section
// reads (direct, prefetch and validateOnly), access confirmations and course/chapter/section
// feedback. Every call is recorded so specs can assert request parameters and confirmation counts.

export const READING_IDS = {
  courseId: "aaaaaaaa-aaaa-4aaa-8aaa-000000000001",
  contentId: "bbbbbbbb-bbbb-4bbb-8bbb-000000000001",
  nextContentId: "bbbbbbbb-bbbb-4bbb-8bbb-000000000002",
  chapters: {
    first: "cccccccc-cccc-4ccc-8ccc-000000000001",
    second: "cccccccc-cccc-4ccc-8ccc-000000000002",
  },
  sections: {
    start: "dddddddd-dddd-4ddd-8ddd-000000000001",
    concept: "dddddddd-dddd-4ddd-8ddd-000000000002",
    advanced: "dddddddd-dddd-4ddd-8ddd-000000000003",
    appendix: "dddddddd-dddd-4ddd-8ddd-000000000004",
  },
  materialVersions: {
    pdf: "99999999-9999-4999-8999-000000000001",
    image: "99999999-9999-4999-8999-000000000002",
    download: "99999999-9999-4999-8999-000000000003",
  },
};

const { chapters, sections, materialVersions } = READING_IDS;

const SECTION_FIXTURES = [
  {
    sectionId: sections.start,
    chapterId: chapters.first,
    chapterTitle: "第 1 章 基础",
    seq: 1,
    title: "1.1 准备开始",
    bodyMarkdown:
      '## 准备开始\n\n准备开始：本节介绍阅读页的使用方式。\n\n::material{ref="eeeeeeee-eeee-4eee-8eee-000000000001"}',
    bytes: 1200,
    references: [
      {
        referenceId: "eeeeeeee-eeee-4eee-8eee-000000000001",
        logicalFileId: "ffffffff-ffff-4fff-8fff-000000000001",
        displayMode: "PDF",
        materialName: "阅读页使用指南",
        materialVersionId: materialVersions.pdf,
      },
    ],
  },
  {
    sectionId: sections.concept,
    chapterId: chapters.first,
    chapterTitle: "第 1 章 基础",
    seq: 2,
    title: "1.2 第一个概念",
    bodyMarkdown: [
      "## 概念说明",
      "",
      "第一个概念：预取只读取与当前节相邻的正文。",
      "",
      "- 要点一",
      "- 要点二",
      "",
      "[课程链接](https://example.test/lesson)",
      "",
      "[危险链接](javascript:alert(1))",
      "",
      "![远程图](https://example.test/remote.png)",
      "",
      '<span id="raw-html">原始 HTML</span>',
      "",
      "```text",
      '::material{ref="eeeeeeee-eeee-4eee-8eee-000000000001"}',
      "```",
      "",
      '::material{ref="eeeeeeee-eeee-4eee-8eee-000000000002"}',
      "",
      '::material{ref="eeeeeeee-eeee-4eee-8eee-000000000003"}',
    ].join("\n"),
    bytes: 8000,
    references: [
      {
        referenceId: "eeeeeeee-eeee-4eee-8eee-000000000002",
        logicalFileId: "ffffffff-ffff-4fff-8fff-000000000002",
        displayMode: "IMAGE",
        materialName: "示意图",
        materialVersionId: materialVersions.image,
      },
      {
        referenceId: "eeeeeeee-eeee-4eee-8eee-000000000003",
        logicalFileId: "ffffffff-ffff-4fff-8fff-000000000003",
        displayMode: "DOWNLOAD",
        materialName: "模拟观测数据",
        materialVersionId: materialVersions.download,
      },
    ],
  },
  {
    sectionId: sections.advanced,
    chapterId: chapters.second,
    chapterTitle: "第 2 章 进阶",
    seq: 1,
    title: "2.1 跨章进阶",
    bodyMarkdown: "## 跨章进阶\n\n跨章进阶：本章第一节与上一章末节相邻。",
    bytes: 60000,
    references: [],
  },
  {
    sectionId: sections.appendix,
    chapterId: chapters.second,
    chapterTitle: "第 2 章 进阶",
    seq: 2,
    title: "2.2 附录",
    bodyMarkdown: "## 附录\n\n附录：用于确认更远的节不会被预取。",
    bytes: 4000,
    references: [],
  },
];

function failure(status, code, message, extra = {}) {
  return { status, json: { code, message, ...extra } };
}

function ok(status, json) {
  return { status, json };
}

// A cancelled request makes fulfil reject; the spec only cares about requests it did not cancel.
async function respond(route, result) {
  try {
    if (result.body !== undefined) {
      await route.fulfill({
        status: result.status,
        headers: result.headers ?? {},
        body: result.body,
      });
    } else {
      await route.fulfill({
        status: result.status,
        headers: result.headers ?? {},
        ...(result.json === undefined ? {} : { json: result.json }),
      });
    }
  } catch {
    return;
  }
}

function fixtureOf(sectionId) {
  return SECTION_FIXTURES.find((section) => section.sectionId === sectionId);
}

function neighbours(sectionId) {
  const index = SECTION_FIXTURES.findIndex((section) => section.sectionId === sectionId);
  const prev = SECTION_FIXTURES[index - 1];
  const next = SECTION_FIXTURES[index + 1];
  return {
    ...(prev ? { prev: { sectionId: prev.sectionId, title: prev.title } } : {}),
    ...(next ? { next: { sectionId: next.sectionId, title: next.title } } : {}),
  };
}

function initialState(options) {
  const state = {
    version: 1,
    contentId: options.contentId ?? READING_IDS.contentId,
    courseOnline: true,
    bindings: options.bindings ?? [],
    tocFailure: null,
    removedSections: new Set(),
    validateOutcome: null,
    materialFailure: null,
    feedbackFailure: null,
    validationGate: null,
    visitFailure: null,
    prefetchBytes: Object.fromEntries(
      SECTION_FIXTURES.map((section) => [section.sectionId, section.bytes]),
    ),
    tocCalls: 0,
    sectionRequests: [],
    materialOpenRequests: [],
    openedReferences: new Map(),
    visitCalls: [],
    feedbackCalls: [],
    replayedVisits: new Map(),
    referenceVersions: new Map(),
  };
  Object.assign(state.prefetchBytes, options.prefetchBytes ?? {});
  return state;
}

function compactSections(chapterId) {
  return SECTION_FIXTURES.filter((section) => section.chapterId === chapterId).map(
    ({ sectionId, seq, title }) => ({ sectionId, seq, title }),
  );
}

function buildOutline(state) {
  return {
    courseId: READING_IDS.courseId,
    contentId: state.contentId,
    chapters: [
      {
        chapterId: chapters.first,
        title: "第 1 章 基础",
        seq: 1,
        sections: compactSections(chapters.first),
      },
      {
        chapterId: chapters.second,
        title: "第 2 章 进阶",
        seq: 2,
        sections: compactSections(chapters.second),
      },
    ],
  };
}

function buildDetail(state, url) {
  const params = new URL(url).searchParams;
  const scope = params.get("materialScope");
  const size = Number(params.get("size") || 20);
  const start = (Number(params.get("page") || 1) - 1) * size;
  const type = params.get("mediaType");
  const all = state.bindings.filter((item) => scope !== "PUBLIC" || item.targetType === "COURSE");
  const items = scope ? [...new Map(all.map((item) => [item.materialId, item])).values()] : all;
  const version = params.get("materialVersionId");
  const filtered = items.filter(
    (item) =>
      (!version || item.materialVersionId === version) && (!type || item.mediaType === type),
  );
  return {
    courseId: READING_IDS.courseId,
    contentId: state.contentId,
    name: "数据结构示例课",
    intro: "本课程用于验证课程阅读、预取与纠错入口。",
    chapters: buildOutline(state).chapters,
    materials: filtered.slice(start, start + size),
    materialTypes: [...new Set(items.map((item) => item.mediaType))],
    materialTotal: filtered.length,
  };
}

function buildBody(state, section, prefetchBytes) {
  return {
    courseId: READING_IDS.courseId,
    contentId: state.contentId,
    sectionId: section.sectionId,
    ...neighbours(section.sectionId),
    title: section.title,
    chapterTitle: section.chapterTitle,
    bodyMarkdown: `${section.bodyMarkdown}\n\n（第 ${state.version} 版）`,
    references: section.references.map((reference) => {
      if (!state.referenceVersions.has(reference.referenceId)) return reference;
      const version = state.referenceVersions.get(reference.referenceId);
      if (version === null) {
        const { materialVersionId: _removed, ...withoutVersion } = reference;
        return withoutVersion;
      }
      return { ...reference, materialVersionId: version };
    }),
    ...(prefetchBytes === undefined ? {} : { prefetchBytes }),
  };
}

function validateOnlyAnswer(state, contentId) {
  switch (state.validateOutcome) {
    case "401":
      return failure(401, "AUTHENTICATION_REQUIRED", "需要登录。");
    case "404":
      return failure(404, "SECTION_NOT_FOUND", "本节不存在或已下线。");
    case "409":
      return failure(409, "COURSE_CONTENT_CHANGED", "内容版本已更新。");
    default:
      return contentId === state.contentId
        ? { status: 204 }
        : failure(409, "COURSE_CONTENT_CHANGED", "内容版本已更新。");
  }
}

function prefetchAnswer(state, sectionId, maxBytes) {
  const budget = Number(maxBytes);
  if (!Number.isSafeInteger(budget) || budget < 0) {
    return failure(400, "INVALID_REQUEST", "预取预算无效。");
  }
  const section = fixtureOf(sectionId);
  const requiredBytes = state.prefetchBytes[sectionId] ?? 0;
  return budget < requiredBytes
    ? ok(200, { prefetchOutcome: "TOO_LARGE", requiredBytes, contentId: state.contentId })
    : ok(200, buildBody(state, section, requiredBytes));
}

function readSection(state, url, sectionId) {
  if (!state.courseOnline) return failure(404, "COURSE_NOT_FOUND", "课程不存在或已下线。");
  if (state.removedSections.has(sectionId)) {
    return failure(404, "SECTION_NOT_FOUND", "本节不存在或已下线。");
  }
  const section = fixtureOf(sectionId);
  if (!section) return failure(404, "SECTION_NOT_FOUND", "本节不存在或已下线。");

  const validateOnly = url.searchParams.get("validateOnly") === "true";
  const maxBytes = url.searchParams.get("maxBytes");
  if (validateOnly && maxBytes !== null) {
    return failure(400, "INVALID_REQUEST", "校验模式不能与预取模式同时使用。");
  }
  if (validateOnly) {
    const contentId = url.searchParams.get("contentId");
    return contentId
      ? validateOnlyAnswer(state, contentId)
      : failure(400, "INVALID_REQUEST", "校验模式需要内容版本。");
  }
  if (maxBytes === null) return ok(200, buildBody(state, section));
  return prefetchAnswer(state, sectionId, maxBytes);
}

function referenceVersionFailure(state, reference, record) {
  if (record.versionId !== undefined) {
    const currentVersion = state.referenceVersions.has(record.referenceId)
      ? state.referenceVersions.get(record.referenceId)
      : reference.materialVersionId;
    if (currentVersion === null) return failure(403, "MATERIAL_OFF_SHELF", "资料已撤下。");
    if (currentVersion !== record.versionId) {
      return failure(403, "MATERIAL_VERSION_SUPERSEDED", "资料版本已更新。");
    }
  }
  return null;
}

function openReference(state, url, courseId, sectionId, referenceId) {
  const record = {
    courseId,
    sectionId,
    referenceId,
    contentId: url.searchParams.get("contentId") ?? undefined,
    versionId: url.searchParams.get("versionId") ?? undefined,
    visitId: url.searchParams.get("visitId") ?? undefined,
  };
  state.materialOpenRequests.push(record);
  if (!state.courseOnline) return failure(404, "COURSE_NOT_FOUND", "课程不存在或已下线。");
  if (record.contentId !== state.contentId) {
    return failure(409, "COURSE_CONTENT_CHANGED", "内容版本已更新。");
  }
  if (!record.visitId) return failure(400, "INVALID_REQUEST", "请求无效。");
  if (state.materialFailure) {
    return failure(
      state.materialFailure.status,
      state.materialFailure.code,
      state.materialFailure.message,
    );
  }
  const section = fixtureOf(sectionId);
  const reference = section?.references.find((entry) => entry.referenceId === referenceId);
  if (!reference) return failure(404, "MATERIAL_NOT_FOUND", "资料不存在或不可访问。");
  const versionFailure = referenceVersionFailure(state, reference, record);
  if (versionFailure) return versionFailure;
  state.openedReferences.set(record.visitId, record.versionId);
  // Playwright does not run page routes for redirects issued by another fulfilled route, so the
  // double answers with the object the production 302 would lead to.
  return {
    status: 200,
    headers: {
      "Content-Type":
        reference.displayMode === "IMAGE"
          ? "image/svg+xml"
          : reference.displayMode === "PDF"
            ? "text/html"
            : "application/octet-stream",
      "Cache-Control": "private, no-store",
    },
    body:
      reference.displayMode === "IMAGE"
        ? '<svg xmlns="http://www.w3.org/2000/svg" width="120" height="60"><rect width="120" height="60" fill="#eaf3ff"/></svg>'
        : reference.displayMode === "PDF"
          ? "<!doctype html><title>资料预览</title><p>资料预览</p>"
          : "资料下载内容",
  };
}

function recordVisit(state, payload) {
  state.visitCalls.push({ ...payload });
  if (state.visitFailure) {
    return failure(state.visitFailure.status, state.visitFailure.code, state.visitFailure.message);
  }
  if (!payload.visitId || !payload.courseId || !payload.contentId) {
    return failure(400, "INVALID_REQUEST", "请求无效。");
  }
  if (payload.courseId !== READING_IDS.courseId) {
    return failure(404, "COURSE_NOT_FOUND", "课程不存在或已下线。");
  }
  if (payload.contentId !== state.contentId) {
    return failure(409, "COURSE_CONTENT_CHANGED", "内容版本已更新。");
  }
  if (payload.sectionId !== undefined && state.removedSections.has(payload.sectionId)) {
    return failure(404, "SECTION_NOT_FOUND", "本节不存在或已下线。");
  }
  const target = [payload.courseId, payload.contentId, payload.sectionId ?? ""].join("/");
  const previous = state.replayedVisits.get(payload.visitId);
  if (previous && previous !== target) {
    return failure(409, "LEARNING_VISIT_CONFLICT", "同一访问编号对应不同内容。");
  }
  state.replayedVisits.set(payload.visitId, target);
  return { status: 204 };
}

function recordFeedback(state, payload, idempotencyKey) {
  state.feedbackCalls.push({ body: payload, idempotencyKey });
  if (
    payload.type === "material_content" &&
    (!payload.materialOpenVisitId ||
      state.openedReferences.get(payload.materialOpenVisitId) !== payload.targetId)
  ) {
    return failure(404, "FEEDBACK_TARGET_NOT_FOUND", "请先打开正式资料。");
  }
  if (state.feedbackFailure) {
    return failure(
      state.feedbackFailure.status,
      state.feedbackFailure.code,
      state.feedbackFailure.message,
    );
  }
  if (!payload.description || !payload.targetId) {
    return failure(400, "INVALID_REQUEST", "请求无效。");
  }
  return {
    status: 201,
    json: {
      feedbackId: "99999999-9999-4999-8999-000000000001",
      stage: "pending",
      revision: 1,
      assignee: null,
      transferReason: null,
      duplicate: false,
    },
  };
}

const coverSvg =
  '<svg xmlns="http://www.w3.org/2000/svg" width="1200" height="400"><rect width="1200" height="400" fill="#eaf3ff"/></svg>';

async function attachRoutes(page, state) {
  await page.route(/\/api\/v1\/public\/course-covers\/[0-9a-f-]+$/u, (route) =>
    respond(route, {
      status: 200,
      headers: { "Content-Type": "image/svg+xml" },
      body: coverSvg,
    }),
  );

  await page.route(/\/api\/v1\/courses\/[0-9a-f-]+\/toc$/u, (route) => {
    state.tocCalls += 1;
    if (state.tocFailure) {
      return respond(
        route,
        failure(state.tocFailure.status, state.tocFailure.code, state.tocFailure.message),
      );
    }
    return state.courseOnline
      ? respond(route, ok(200, buildOutline(state)))
      : respond(route, failure(404, "COURSE_NOT_FOUND", "课程不存在或已下线。"));
  });

  await page.route(/\/api\/v1\/courses\/[0-9a-f-]+\/sections\/[0-9a-f-]+(?:\?.*)?$/u, (route) => {
    const url = new URL(route.request().url());
    const parts = url.pathname.split("/");
    const sectionId = parts[parts.length - 1];
    const maxBytes = url.searchParams.get("maxBytes");
    state.sectionRequests.push({
      sectionId,
      maxBytes: maxBytes === null ? undefined : Number(maxBytes),
      validateOnly: url.searchParams.get("validateOnly") === "true",
      contentId: url.searchParams.get("contentId") ?? undefined,
    });
    const gate = state.validationGate;
    if (gate && url.searchParams.get("validateOnly") === "true") {
      return gate.promise.then(() => respond(route, readSection(state, url, sectionId)));
    }
    return respond(route, readSection(state, url, sectionId));
  });

  await page.route(/\/api\/v1\/courses\/[0-9a-f-]+(?:\?.*)?$/u, (route) =>
    state.courseOnline
      ? respond(route, ok(200, buildDetail(state, route.request().url())))
      : respond(route, failure(404, "COURSE_NOT_FOUND", "课程不存在或已下线。")),
  );

  await page.route(
    /\/api\/v1\/courses\/[0-9a-f-]+\/sections\/[0-9a-f-]+\/references\/[0-9a-f-]+\/open(?:\?.*)?$/u,
    (route) => {
      const url = new URL(route.request().url());
      const parts = url.pathname.split("/");
      return respond(route, openReference(state, url, parts[4], parts[6], parts[8]));
    },
  );

  await page.route(/\/api\/v1\/learning\/visits$/u, (route) =>
    respond(route, recordVisit(state, route.request().postDataJSON())),
  );

  await page.route(/\/api\/v1\/feedbacks$/u, (route) =>
    respond(
      route,
      recordFeedback(
        state,
        route.request().postDataJSON(),
        route.request().headers()["idempotency-key"],
      ),
    ),
  );
}

export function createReadingDouble(options = {}) {
  const state = initialState(options);

  return {
    state,
    attach: (page) => attachRoutes(page, state),
    get tocCalls() {
      return state.tocCalls;
    },
    get sectionRequests() {
      return state.sectionRequests;
    },
    get materialOpenRequests() {
      return state.materialOpenRequests;
    },
    get prefetchRequests() {
      return state.sectionRequests.filter(({ maxBytes }) => maxBytes !== undefined);
    },
    get visitCalls() {
      return state.visitCalls;
    },
    get feedbackCalls() {
      return state.feedbackCalls;
    },
    visitsFor(sectionId) {
      return state.visitCalls.filter((visit) => visit.sectionId === sectionId);
    },
    /** Publishes a new course version; cached bodies then revalidate with 409. */
    bumpVersion() {
      state.version += 1;
      state.contentId = READING_IDS.nextContentId;
    },
    setValidateOutcome(outcome) {
      state.validateOutcome = outcome;
    },
    removeSection(sectionId) {
      state.removedSections.add(sectionId);
    },
    setCourseOnline(online) {
      state.courseOnline = online;
    },
    failFeedback(failureOptions) {
      state.feedbackFailure = failureOptions;
    },
    failMaterial(failureOptions) {
      state.materialFailure = failureOptions;
    },
    failVisit(failureOptions) {
      state.visitFailure = failureOptions;
    },
    failToc(failureOptions) {
      state.tocFailure = failureOptions;
    },
    /** Replaces a reference's active version; null removes it as if the material were withdrawn. */
    setReferenceVersion(referenceId, materialVersionId) {
      state.referenceVersions.set(referenceId, materialVersionId);
    },
    /** Holds validateOnly responses so a spec can inspect the optimistic state before the 204. */
    holdValidation() {
      let release = () => {};
      const promise = new Promise((resolve) => {
        release = resolve;
      });
      state.validationGate = { promise };
      return () => {
        state.validationGate = null;
        release();
      };
    },
  };
}

export function courseBindings() {
  const titles = [
    "课程学习指南",
    "数据结构知识导图",
    "算法复杂度速查表",
    "实验环境配置",
    "课程实验手册",
    "期末复习提纲",
    "栈与队列练习题",
    "树的遍历示意图",
  ];
  const items = titles.map((materialName, i) => ({
    materialId: `12345678-aaaa-4aaa-8aaa-00000000000${i}`,
    materialVersionId: `22345678-aaaa-4aaa-8aaa-00000000000${i}`,
    materialName,
    mediaType: i === 1 || i === 7 ? "image/png" : "application/pdf",
    targetType: i < 6 ? "COURSE" : "SECTION",
    ...(i >= 6 ? { targetId: sections.concept } : {}),
  }));
  return [...items, { ...items[0], targetType: "SECTION", targetId: sections.start }];
}
