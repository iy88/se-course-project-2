// Local test-only API double for admin-web course review and taxonomy pages.
// The production router does not mount `/course-review-requests`,
// `/course-review-requests/:requestId` or `/course-taxonomy` yet; these pages are exported from
// `src/pages/CourseReviewsPage.tsx`, `CourseReviewDetailPage.tsx` and `CourseTaxonomyPage.tsx`
// for the shared route owner to wire later. Future Playwright specs can attach it with
// `mockAdminApi(page, { invitations: createCourseReviewDouble() })`, matching the existing
// admin-api.mjs pattern. This module is not imported by production code.

const REQUEST_ID = "abababab-abab-4bab-8bab-abababababab";
const COURSE_ID = "cdcdcdcd-cdcd-4dcd-8dcd-cdcdcdcdcdcd";
const CATEGORY_ID = "efefefef-efef-4fef-8fef-efefefefefef";
const TAG_ID = "12121212-1212-4212-8212-121212121212";
const NEW_TAG_ID = "12121212-1212-4212-8212-121212121213";
const CANDIDATE_ID = "45454545-4545-4545-8545-454545454545";
const CHAPTER_TWO_ID = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbb2";
const SECTION_TWO_ID = "cccccccc-cccc-4ccc-8ccc-ccccccccccc2";
const ADMIN = { accountId: "11111111-1111-4111-8111-111111111111", displayName: "示例管理员" };
const APPLICANT = { accountId: "33333333-3333-4333-8333-333333333333", displayName: "示例教师" };
const NOW = "2026-12-10T02:00:00Z";
const COVER_PNG = Buffer.from(
  "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=",
  "base64",
);

function clone(value) {
  return JSON.parse(JSON.stringify(value));
}

function ok(status, json) {
  return { status, json };
}

function failure(status, code, message) {
  return { status, json: { code, message } };
}

function updateCandidate() {
  return {
    content: {
      name: "示例课程",
      intro: "送审冻结的课程简介。",
      cover: `/api/v1/courses/${COURSE_ID}/covers/${CANDIDATE_ID}?v=update`,
      chapters: [
        { chapterId: "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbb1", seq: 1, title: "第一章" },
        { chapterId: CHAPTER_TWO_ID, seq: 2, title: "第二章（新增）" },
      ],
      sections: [
        {
          sectionId: "cccccccc-cccc-4ccc-8ccc-ccccccccccc1",
          chapterId: "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbb1",
          title: "第一节",
          seq: 1,
          bodyMarkdown:
            '## 正文\n\n更新后的正文。\n\n::material{ref="r1"}\n\n::material{ref="r2"}\n',
          references: [
            {
              referenceId: "r1",
              logicalFileId: "11111111-1111-4111-8111-111111111111",
              displayMode: "IMAGE",
            },
            {
              referenceId: "r2",
              logicalFileId: "11111111-1111-4111-8111-111111111112",
              displayMode: "PDF",
            },
          ],
        },
        {
          sectionId: SECTION_TWO_ID,
          chapterId: CHAPTER_TWO_ID,
          title: "新增小节",
          seq: 1,
          bodyMarkdown: "## 新节\n\n新增小节正文。\n",
          references: [],
        },
      ],
    },
    bindings: [
      {
        targetType: "SECTION",
        targetId: "cccccccc-cccc-4ccc-8ccc-ccccccccccc1",
        materialId: "22222222-2222-4222-8222-222222222221",
        materialName: "示例图片",
        versionLabel: "v1",
        openable: true,
      },
      {
        targetType: "SECTION",
        targetId: SECTION_TWO_ID,
        materialId: "22222222-2222-4222-8222-222222222222",
        materialName: "示例讲义",
        versionLabel: "v2",
        openable: true,
      },
    ],
  };
}

function updatePrevious() {
  return {
    snapshotId: "98989898-9898-4989-8989-989898989898",
    event: "FIRST_PUBLISH",
    publishedFlag: true,
    takenAt: NOW,
    content: {
      name: "示例课程",
      intro: "上一版课程简介。",
      cover: `/api/v1/courses/${COURSE_ID}/covers/${CANDIDATE_ID}?v=previous`,
      chapters: [{ chapterId: "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbb1", seq: 1, title: "第一章" }],
      sections: [
        {
          sectionId: "cccccccc-cccc-4ccc-8ccc-ccccccccccc1",
          chapterId: "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbb1",
          title: "第一节",
          seq: 1,
          bodyMarkdown: '## 正文\n\n旧正文。\n\n::material{ref="r1"}\n',
          references: [
            {
              referenceId: "r1",
              logicalFileId: "11111111-1111-4111-8111-111111111111",
              displayMode: "IMAGE",
            },
          ],
        },
      ],
    },
    bindings: [
      {
        targetType: "SECTION",
        targetId: "cccccccc-cccc-4ccc-8ccc-ccccccccccc1",
        materialId: "22222222-2222-4222-8222-222222222221",
        materialName: "示例图片",
        versionLabel: "v1",
        openable: true,
      },
    ],
    taxonomy: {
      draftRevision: 4,
      category: {
        id: CATEGORY_ID,
        name: "计算机基础",
        status: "ACTIVE",
        sortOrder: 10,
        directoryRevision: 1,
      },
      tags: [{ id: TAG_ID, name: "算法", status: "ACTIVE", sortOrder: 10, directoryRevision: 1 }],
      renameCategory: null,
      renameTags: [],
    },
  };
}

function updateTaxonomy() {
  return {
    draftRevision: 5,
    category: {
      id: CATEGORY_ID,
      name: "计算机基础",
      status: "ACTIVE",
      sortOrder: 10,
      directoryRevision: 1,
    },
    tags: [
      { id: TAG_ID, name: "算法", status: "ACTIVE", sortOrder: 10, directoryRevision: 1 },
      { id: NEW_TAG_ID, name: "新标签", status: "PROPOSED", sortOrder: 10, directoryRevision: 1 },
    ],
    renameCategory: null,
    renameTags: [{ directoryId: TAG_ID, expectedDirectoryRevision: 1, name: "算法基础" }],
  };
}

function createState() {
  return {
    reviewStatus: "OPEN",
    publication: { attempt: 1, failed: false },
    retryResponses: new Map(),
    retryRequestKeys: [],
    request: {
      requestId: REQUEST_ID,
      courseId: COURSE_ID,
      courseName: "示例课程",
      type: "FIRST_PUBLISH",
      status: "OPEN",
      targetRevision: 4,
      applicant: APPLICANT,
      submittedAt: NOW,
    },
    candidate: {
      content: {
        name: "示例课程",
        intro: "送审冻结的课程简介。",
        cover: `/api/v1/courses/${COURSE_ID}/covers/${CANDIDATE_ID}?v=initial`,
        chapters: [{ chapterId: "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbb1", seq: 1, title: "第一章" }],
        sections: [
          {
            sectionId: "cccccccc-cccc-4ccc-8ccc-ccccccccccc1",
            chapterId: "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbb1",
            title: "第一节",
            seq: 1,
            bodyMarkdown: '## 正文\n\n::material{ref="r1"}\n',
            references: [
              {
                referenceId: "r1",
                logicalFileId: "11111111-1111-4111-8111-111111111111",
                displayMode: "IMAGE",
              },
            ],
          },
        ],
      },
      bindings: [
        {
          targetType: "SECTION",
          targetId: "cccccccc-cccc-4ccc-8ccc-ccccccccccc1",
          materialId: "22222222-2222-4222-8222-222222222222",
          materialName: "示例讲义",
          versionLabel: "v1",
          openable: true,
        },
      ],
    },
    previous: null,
    taxonomy: {
      draftRevision: 4,
      category: {
        id: CATEGORY_ID,
        name: "计算机基础",
        status: "ACTIVE",
        sortOrder: 10,
        directoryRevision: 1,
      },
      tags: [{ id: TAG_ID, name: "算法", status: "ACTIVE", sortOrder: 10, directoryRevision: 1 }],
      renameCategory: null,
      renameTags: [],
    },
    taxonomyEntries: [
      {
        id: CATEGORY_ID,
        name: "计算机基础",
        status: "ACTIVE",
        sortOrder: 10,
        directoryRevision: 1,
      },
      {
        id: "efefefef-efef-4fef-8fef-efefefefef01",
        name: "数据结构",
        status: "ACTIVE",
        sortOrder: 30,
        directoryRevision: 2,
      },
    ],
    tags: [{ id: TAG_ID, name: "算法", status: "ACTIVE", sortOrder: 10, directoryRevision: 1 }],
    attachedMaterials: [],
    decisions: [],
  };
}

function handleReviewList(state, method, path, query) {
  if (path !== "/admin/course-review-requests" || method !== "GET") return undefined;
  return ok(200, {
    items: query.status && query.status !== state.request.status ? [] : [clone(state.request)],
    total: 1,
    page: 1,
    size: 20,
  });
}

function handleCover(state, request) {
  if (request.method !== "GET" || !/^\/courses\/[^/]+\/covers\/[^/]+$/.test(request.path)) {
    return undefined;
  }
  const variant = request.query?.v ?? "";
  return {
    status: 200,
    headers: { "content-type": state.coverMediaType ?? "image/png" },
    body: state.coverImages?.[variant] ?? state.coverBytes ?? COVER_PNG,
  };
}

function handleReviewDetail(state, method, match) {
  if (!match || method !== "GET") return undefined;
  if (decodeURIComponent(match[1]) !== REQUEST_ID) {
    return failure(404, "REVIEW_REQUEST_NOT_FOUND", "申请不存在。");
  }
  return ok(200, {
    request: clone(state.request),
    candidate: clone(state.candidate),
    previous: state.previous ? clone(state.previous) : null,
    taxonomy: clone(state.taxonomy),
    attachedMaterials: clone(state.attachedMaterials),
  });
}

function decisionPayload(body) {
  if (body?.decision !== "REJECT") return {};
  const reject = {
    reason: body.reason,
    requireModification: Boolean(body.requireModification),
    modificationRequirement: body.modificationRequirement ?? null,
  };
  if (body.requireModification) {
    reject.maintenanceItemId = "13131313-1313-4313-8313-131313131313";
  }
  return reject;
}

function handleDecision(state, method, match, body) {
  if (!match || method !== "POST") return undefined;
  if (decodeURIComponent(match[1]) !== REQUEST_ID) {
    return failure(404, "REVIEW_REQUEST_NOT_FOUND", "申请不存在。");
  }
  if (state.request.status !== "OPEN") {
    return failure(409, "REVIEW_REQUEST_CLOSED", "申请已结束。");
  }
  if (body?.decision === "REJECT" && body?.requireModification && !body?.modificationRequirement) {
    return failure(400, "MODIFICATION_REQUIREMENT_REQUIRED", "请填写修改要求。");
  }
  if (body?.decision === "APPROVE" && body?.targetRevision !== state.request.targetRevision) {
    return failure(409, "DRAFT_REVISION_STALE", "目标版本已变化。");
  }
  const status = body?.decision === "REJECT" ? "REJECTED" : "APPROVED";
  state.request = {
    ...state.request,
    status,
    reviewer: ADMIN,
    decidedAt: NOW,
    ...decisionPayload(body),
  };
  state.decisions.push(clone(body));
  return ok(200, clone(state.request));
}

function headerValue(headers, name) {
  const entry = Object.entries(headers ?? {}).find(
    ([key]) => key.toLowerCase() === name.toLowerCase(),
  );
  return typeof entry?.[1] === "string" ? entry[1] : undefined;
}

function handlePublicationRetry(state, method, match, serverState, headers) {
  if (!match || method !== "POST") return undefined;
  if (serverState.session.accountId !== ADMIN.accountId) {
    return failure(403, "FORBIDDEN", "当前账号没有此操作权限。");
  }
  const idempotencyKey = headerValue(headers, "Idempotency-Key");
  if (!idempotencyKey) return failure(400, "INPUT_INVALID", "缺少幂等键。");
  state.retryRequestKeys.push(idempotencyKey);
  const cached = state.retryResponses.get(idempotencyKey);
  if (cached) return ok(202, clone(cached));
  const contentId = decodeURIComponent(match[1]);
  if (state.request.publishedContentId !== contentId) {
    return failure(409, "CANDIDATE_SUPERSEDED", "该发布候选已作废或不再属于当前课程版本。");
  }
  if (!state.publication.failed) {
    return failure(409, "CANDIDATE_NOT_RETRYABLE", "该候选当前不在可重试的发布失败状态。");
  }
  state.publication.failed = false;
  state.publication.attempt += 1;
  const accepted = {
    candidateId: contentId,
    publicationEpoch: 0,
    attempt: state.publication.attempt,
  };
  state.retryResponses.set(idempotencyKey, accepted);
  return ok(202, clone(accepted));
}

function handleReviewRoute(state, request, serverState) {
  const { method, path, query, body } = request;
  const list = handleReviewList(state, method, path, query);
  if (list) return list;
  const detailMatch = /^\/admin\/course-review-requests\/([^/]+)$/.exec(path);
  const detail = handleReviewDetail(state, method, detailMatch);
  if (detail) return detail;
  const decisionMatch = /^\/review-requests\/([^/]+)\/decisions$/.exec(path);
  if (decisionMatch) return handleDecision(state, method, decisionMatch, body);
  const retryMatch = /^\/admin\/course-publications\/([^/]+)\/retry$/.exec(path);
  return handlePublicationRetry(state, method, retryMatch, serverState, request.headers);
}

function taxonomySource(state, query) {
  return query.kind === "tag" ? state.tags : state.taxonomyEntries;
}

function handleTaxonomyList(state, method, path, query) {
  if (path !== "/course-taxonomy" || method !== "GET") return undefined;
  const source = taxonomySource(state, query)
    .filter((item) => item.name.includes(query.keyword ?? ""))
    .sort((a, b) => a.sortOrder - b.sortOrder);
  return ok(200, { items: clone(source), total: source.length, page: 1, size: 20 });
}

function handleTaxonomyManage(state, method, match, query, body) {
  if (!match || method !== "PUT") return undefined;
  const entry = taxonomySource(state, query).find(
    (item) => item.id === decodeURIComponent(match[1]),
  );
  if (!entry) return failure(404, "COURSE_TAXONOMY_NOT_FOUND", "目录项不存在。");
  if (body?.expectedDirectoryRevision !== entry.directoryRevision) {
    return failure(409, "DIRECTORY_REVISION_CONFLICT", "目录项已更新。");
  }
  if (typeof body.disabled === "boolean") {
    if (body.disabled && entry.id === CATEGORY_ID) {
      return failure(409, "DIRECTORY_IN_USE", "目录项仍被上线课程引用。");
    }
    entry.status = body.disabled ? "DISABLED" : "ACTIVE";
  }
  if (typeof body.sortOrder === "number") entry.sortOrder = body.sortOrder;
  entry.directoryRevision += 1;
  return ok(200, clone(entry));
}

function handleTaxonomyRoute(state, request) {
  const { method, path, query, body } = request;
  const list = handleTaxonomyList(state, method, path, query);
  if (list) return list;
  const manageMatch = /^\/admin\/course-taxonomy\/([^/]+)$/.exec(path);
  return handleTaxonomyManage(state, method, manageMatch, query, body);
}

function markPublicationInvalidated(scenario, state, failureCode) {
  scenario.setUpdateScenario();
  state.retryResponses.clear();
  state.retryRequestKeys.length = 0;
  state.request = {
    ...state.request,
    status: "APPROVED",
    reviewer: ADMIN,
    decidedAt: NOW,
    publishedContentId: CANDIDATE_ID,
    precheck: [
      {
        code: "PUBLICATION_INVALIDATED",
        message: "发布候选已失效，需要修改草稿后重新送审。",
        failureCode,
      },
    ],
  };
  state.publication = { attempt: 1, failed: false };
}

function applyCoverOptions(state, { coverBytes, coverImages, coverMediaType }) {
  if (coverBytes || coverImages) {
    state.coverBytes = coverBytes;
    state.coverImages = coverImages;
    state.coverMediaType = coverMediaType ?? "image/png";
  }
  return state;
}

function reviewScenarioControls(state) {
  return {
    /** Switches the queue to an update-publish request with previous snapshot and taxonomy. */
    setUpdateScenario() {
      state.request = {
        ...state.request,
        type: "UPDATE_PUBLISH",
        status: "OPEN",
        targetRevision: 5,
        precheck: [],
      };
      state.candidate = updateCandidate();
      state.previous = updatePrevious();
      state.taxonomy = updateTaxonomy();
    },
    /** Makes the update candidate explicitly remove the previous cover. */
    setUpdateRemovesCover() {
      this.setUpdateScenario();
      state.candidate.content.cover = null;
    },
    setPrecheck(items) {
      state.request = { ...state.request, precheck: clone(items) };
    },
    setJointMaterials(materials) {
      state.attachedMaterials = clone(materials);
      state.request = {
        ...state.request,
        jointReview: true,
        publicationProgress: state.request.publicationProgress ?? "PENDING",
      };
    },
  };
}

function publicationScenarioControls(state) {
  return {
    /** Marks the approved update candidate as a failed publication with retry available. */
    setPublicationFailed(failureCode = "INDEX_EXECUTION_FAILED") {
      this.setUpdateScenario();
      state.retryResponses.clear();
      state.retryRequestKeys.length = 0;
      state.request = {
        ...state.request,
        status: "APPROVED",
        reviewer: ADMIN,
        decidedAt: NOW,
        publishedContentId: CANDIDATE_ID,
        precheck: [
          {
            code: "PUBLICATION_FAILED",
            message: "课程发布失败。",
            failureCode,
          },
        ],
      };
      state.publication = { attempt: 1, failed: true };
    },
    /** Marks the approved update candidate as invalidated by a business conflict (not retryable). */
    setPublicationInvalidated(failureCode = "BINDING_MATERIAL_NOT_AVAILABLE") {
      markPublicationInvalidated(this, state, failureCode);
    },
    setPublicationPending() {
      this.setUpdateScenario();
      state.request = {
        ...state.request,
        status: "APPROVED",
        reviewer: ADMIN,
        decidedAt: NOW,
        publishedContentId: CANDIDATE_ID,
        precheck: [
          {
            code: "PUBLICATION_PENDING",
            message: "发布核验排队中（INDEX_PENDING），管理员可稍后查看。",
          },
        ],
      };
      state.publication = { attempt: 2, failed: false };
    },
    setPublicationSuperseded() {
      this.setUpdateScenario();
      state.request = {
        ...state.request,
        status: "APPROVED",
        reviewer: ADMIN,
        decidedAt: NOW,
        publishedContentId: CANDIDATE_ID,
        precheck: [
          {
            code: "PUBLICATION_SUPERSEDED",
            message: "该发布候选已被新版本替代（SUPERSEDED_INTERNAL），请重新送审。",
          },
        ],
      };
      state.publication = { attempt: 1, failed: false };
    },
  };
}

export function createCourseReviewDouble(options = {}) {
  const state = applyCoverOptions(createState(), options);

  function handle(request, serverState) {
    if (request.path.startsWith("/account/")) return undefined;
    if (!serverState?.session) {
      return failure(401, "AUTHENTICATION_REQUIRED", "需要登录。");
    }
    const review = handleReviewRoute(state, request, serverState);
    if (review) return review;
    const cover = handleCover(state, request);
    if (cover) return cover;
    return handleTaxonomyRoute(state, request);
  }

  return {
    state,
    handle,
    requestId: REQUEST_ID,
    courseId: COURSE_ID,
    candidateId: CANDIDATE_ID,
    ...reviewScenarioControls(state),
    ...publicationScenarioControls(state),
  };
}
