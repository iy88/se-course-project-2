// Same-origin test double for the I02-01 course authoring endpoints used by the teacher workbench.
// It models GET /me/courses, POST /courses, draft metadata/structure/section body/taxonomy,
// course taxonomy choices, review/offline requests and withdraw. State lives in memory only.

import { randomUUID } from "node:crypto";
import { coverStorageOrigin, handleCoverRequest } from "./course-cover-api.mjs";

const TEACHER = {
  accountId: "00000000-0000-4000-8000-000000000002",
  displayName: "示例教师",
};

const COURSE_ID = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaa1";
const PUBLISHED_COURSE_ID = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaa2";
const CHAPTER_ID = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbb1";
const SECTION_ID = "cccccccc-cccc-4ccc-8ccc-ccccccccccc1";
const SECTION_TWO_ID = "cccccccc-cccc-4ccc-8ccc-ccccccccccc2";
const CATEGORY_ID = "dddddddd-dddd-4ddd-8ddd-ddddddddddd1";
const TAG_ID = "eeeeeeee-eeee-4eee-8eee-eeeeeeeeeee1";

const NOW = "2026-12-10T02:00:00Z";

const MATERIALS = [
  {
    materialId: "22222222-2222-4222-8222-222222222221",
    logicalFileId: "11111111-1111-4111-8111-111111111111",
    fileName: "示意图.png",
    mediaType: "image/png",
  },
  {
    materialId: "22222222-2222-4222-8222-222222222222",
    logicalFileId: "11111111-1111-4111-8111-111111111112",
    fileName: "课程讲义.pdf",
    mediaType: "application/pdf",
  },
  {
    materialId: "22222222-2222-4222-8222-222222222223",
    logicalFileId: "11111111-1111-4111-8111-111111111113",
    fileName: "练习数据.zip",
    mediaType: "application/zip",
  },
  {
    materialId: "22222222-2222-4222-8222-222222222224",
    logicalFileId: "11111111-1111-4111-8111-111111111114",
    fileName: "不可用图片.png",
    mediaType: "image/png",
    failPreview: true,
  },
  {
    materialId: "22222222-2222-4222-8222-222222222225",
    logicalFileId: "11111111-1111-4111-8111-111111111115",
    fileName: "受限资料.pdf",
    mediaType: "application/pdf",
    restricted: true,
  },
];

const PNG_BYTES = Buffer.from(
  "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=",
  "base64",
);
const PDF_BYTES = Buffer.from("%PDF-1.4\n%%EOF\n");

function clone(value) {
  return JSON.parse(JSON.stringify(value));
}

function failure(status, code, message) {
  return { status, json: { code, message } };
}

function courseNotFound() {
  return failure(404, "COURSE_NOT_FOUND", "课程不存在。");
}

function revisionConflict() {
  return failure(409, "DRAFT_REVISION_CONFLICT", "草稿已被更新。");
}

function createDraft(
  state,
  { courseId, name, intro, published = null, revision = 1, withSection = false },
) {
  const chapters = withSection
    ? [
        {
          chapterId: CHAPTER_ID,
          seq: 1,
          title: "第一章",
          sections: [
            { sectionId: SECTION_ID, seq: 1, title: "第一节" },
            { sectionId: SECTION_TWO_ID, seq: 2, title: "第二节" },
          ],
        },
      ]
    : [];
  state.drafts.set(courseId, {
    courseId,
    contentId: `00000000-0000-4000-8000-${courseId.slice(-12)}`,
    name,
    intro,
    cover: null,
    draftRevision: revision,
    maintainers: [TEACHER],
    chapters,
    bindings: [],
    published,
    openReviewRequest: null,
    pendingOfflineRequest: null,
    publication: null,
    taxonomy: {
      categoryId: null,
      tagIds: [],
      renameCategory: null,
      renameTags: [],
    },
  });
}

function sectionBody(sectionId, draftRevision, bodyMarkdown = "", references = []) {
  return { draftRevision, bodyMarkdown, references };
}

function createState() {
  const state = {
    conflictNextSave: false,
    sectionSaveFailure: null,
    categories: [
      {
        id: CATEGORY_ID,
        name: "计算机基础",
        status: "ACTIVE",
        directoryRevision: 1,
      },
      {
        id: "dddddddd-dddd-4ddd-8ddd-ddddddddddd2",
        name: "数据结构",
        status: "ACTIVE",
        directoryRevision: 2,
      },
    ],
    tags: [
      { id: TAG_ID, name: "算法", status: "ACTIVE", directoryRevision: 1 },
      {
        id: "eeeeeeee-eeee-4eee-8eee-eeeeeeeeeee2",
        name: "编程",
        status: "ACTIVE",
        directoryRevision: 3,
      },
    ],
    courses: new Map(),
    drafts: new Map(),
    coverUploads: new Map(),
    materialStates: new Map(),
    bodies: new Map(),
    reviews: new Map(),
    submissionPrecheck: [{ code: "BINDING_CHECK", message: "资料绑定检查通过。" }],
  };

  createDraft(state, {
    courseId: COURSE_ID,
    name: "示例课程",
    intro: "用于课程编辑测试的示例课程。",
    revision: 3,
    withSection: true,
  });
  state.drafts.get(COURSE_ID).bindings = [
    {
      bindingId: "33333333-3333-4333-8333-333333333331",
      targetType: "SECTION",
      targetId: SECTION_ID,
      materialId: MATERIALS[0].materialId,
      materialName: MATERIALS[0].fileName,
      materialOpenable: true,
    },
  ];
  state.bodies.set(SECTION_ID, {
    bodyMarkdown: '## 欢迎\n\n这是第一节正文。\n\n::material{ref="r1"}\n',
    references: [
      {
        referenceId: "r1",
        logicalFileId: "11111111-1111-4111-8111-111111111111",
        displayMode: "IMAGE",
      },
    ],
  });
  state.bodies.set(SECTION_TWO_ID, { bodyMarkdown: "", references: [] });

  createDraft(state, {
    courseId: PUBLISHED_COURSE_ID,
    name: "已上线课程",
    intro: "用于下线申请测试。",
    revision: 2,
    withSection: true,
    published: { publishedContentId: "99999999-9999-4999-8999-999999999991", publishedAt: NOW },
  });
  return state;
}

function draftView(state, courseId) {
  const draft = state.drafts.get(courseId);
  const taxonomy = draft.taxonomy;
  const category = taxonomy.categoryId
    ? ([...state.categories, ...state.tags].find((entry) => entry.id === taxonomy.categoryId) ??
      null)
    : null;
  const tags = taxonomy.tagIds
    .map((id) => state.tags.find((entry) => entry.id === id))
    .filter(Boolean);
  return {
    courseId: draft.courseId,
    contentId: draft.contentId,
    name: draft.name,
    intro: draft.intro,
    cover: draft.cover,
    draftRevision: draft.draftRevision,
    maintainers: draft.maintainers,
    chapters: draft.chapters.map((chapter) => ({
      chapterId: chapter.chapterId,
      seq: chapter.seq,
      title: chapter.title,
      sections: chapter.sections.map((section) => ({
        ...section,
        bindingCount: draft.bindings.filter(
          (binding) => binding.targetType === "SECTION" && binding.targetId === section.sectionId,
        ).length,
      })),
    })),
    bindings: draft.bindings,
    materials: draft.bindings
      .map((binding) => MATERIALS.find((material) => material.materialId === binding.materialId))
      .filter(Boolean)
      .filter((material, index, all) => all.indexOf(material) === index)
      .map((material) => ({
        materialId: material.materialId,
        materialName: material.fileName,
        logicalFileId: material.logicalFileId,
        fileName: material.fileName,
        mediaType: material.mediaType,
        availableVersionId: material.logicalFileId,
        availableVersionNo: 1,
        targetVersionId: material.logicalFileId,
        targetVersionNo: 1,
        targetVersionStatus: "AVAILABLE",
        targetFileId: material.logicalFileId,
        targetFileUploadState: "CONFIRMED",
        targetFileExtractionState: "READY",
        bindable: true,
        maintainedByActor: true,
        shared: false,
        waitingForTargetVersion: false,
        ...state.materialStates.get(material.materialId),
      })),
    previouslyPublished: Boolean(draft.previouslyPublished || draft.published),
    published: draft.published,
    openReviewRequest: draft.openReviewRequest,
    pendingOfflineRequest: draft.pendingOfflineRequest,
    publication: draft.publication,
    taxCategory: category,
    taxTags: tags,
  };
}

function taxonomyView(state, draft) {
  const tax = draft.taxonomy;
  const category = tax.categoryId
    ? (state.categories.find((entry) => entry.id === tax.categoryId) ?? null)
    : null;
  const tags = tax.tagIds.map((id) => state.tags.find((entry) => entry.id === id)).filter(Boolean);
  return {
    draftRevision: draft.draftRevision,
    category,
    tags,
    renameCategory: tax.renameCategory,
    renameTags: tax.renameTags,
  };
}

function listCourses(state, query) {
  const keyword = String(query.keyword ?? "").trim();
  const rows = [...state.drafts.values()]
    .filter((draft) => keyword === "" || draft.name.includes(keyword))
    .map((draft) => ({
      courseId: draft.courseId,
      name: draft.name,
      draftRevision: draft.draftRevision,
      publishedContentId: draft.published?.publishedContentId ?? null,
      openReviewRequestId: draft.openReviewRequest?.requestId ?? null,
      updatedAt: NOW,
    }));
  return { status: 200, json: { items: rows, total: rows.length, page: 1, size: 20 } };
}

function createCourse(state, body) {
  const name = String(body?.name ?? "").trim();
  if (!name) return failure(400, "INPUT_INVALID", "请填写课程名称。");
  const courseId = randomUUID();
  createDraft(state, { courseId, name, intro: String(body?.intro ?? ""), revision: 1 });
  return { status: 201, json: { courseId, draftRevision: 1 } };
}

function listTaxonomyChoices(state, query) {
  const source = query.kind === "tag" ? state.tags : state.categories;
  const items = source.filter((entry) => entry.status === "ACTIVE" || entry.status === "PROPOSED");
  return {
    status: 200,
    json: { items: clone(items), page: 1, size: 100, total: items.length },
  };
}

function getDraft(state, courseId) {
  const draft = state.drafts.get(courseId);
  if (!draft) return courseNotFound();
  return { status: 200, json: draftView(state, draft.courseId) };
}

function saveDraftMetadata(state, draft, body) {
  if (state.conflictNextSave) {
    state.conflictNextSave = false;
    return revisionConflict();
  }
  if (body?.draftRevision !== draft.draftRevision) {
    return revisionConflict();
  }
  draft.name = String(body.name ?? "");
  draft.intro = String(body.intro ?? "");
  draft.draftRevision += 1;
  return { status: 200, json: { draftRevision: draft.draftRevision } };
}

function handleDraftRoot(state, request) {
  const match = /^\/courses\/([^/]+)\/draft$/.exec(request.path);
  if (!match) return undefined;
  const courseId = decodeURIComponent(match[1]);
  if (request.method === "GET") return getDraft(state, courseId);
  if (request.method !== "PUT") return undefined;
  const draft = state.drafts.get(courseId);
  if (!draft) return courseNotFound();
  return saveDraftMetadata(state, draft, request.body);
}

function handleStructureUpdate(state, request) {
  const match = /^\/courses\/([^/]+)\/draft\/structure$/.exec(request.path);
  if (!match || request.method !== "PUT") return undefined;
  const draft = state.drafts.get(decodeURIComponent(match[1]));
  if (!draft) return courseNotFound();
  if (request.body?.draftRevision !== draft.draftRevision) {
    return revisionConflict();
  }
  const chapters = (request.body.chapters ?? []).map((chapter, chapterIndex) => ({
    chapterId: chapter.chapterId ?? randomUUID(),
    seq: chapterIndex + 1,
    title: String(chapter.title ?? ""),
    sections: (chapter.sections ?? []).map((section, sectionIndex) => {
      const sectionId = section.sectionId ?? randomUUID();
      if (!state.bodies.has(sectionId)) {
        state.bodies.set(sectionId, { bodyMarkdown: "", references: [] });
      }
      return {
        sectionId,
        seq: sectionIndex + 1,
        title: String(section.title ?? ""),
      };
    }),
  }));
  draft.chapters = chapters;
  draft.draftRevision += 1;
  const view = {
    draftRevision: draft.draftRevision,
    chapters: chapters.map(({ chapterId, seq, title, sections }) => ({
      chapterId,
      seq,
      title,
      sections: sections.map(({ sectionId, seq: sSeq, title: sTitle }) => ({
        sectionId,
        seq: sSeq,
        title: sTitle,
      })),
    })),
  };
  return { status: 200, json: view };
}

function bindingKey(targetType, targetId, materialId) {
  return `${targetType}|${targetId ?? ""}|${materialId}`;
}

function resolveBindings(draft, inputs) {
  const existing = new Map(
    draft.bindings.map((binding) => [
      bindingKey(binding.targetType, binding.targetId, binding.materialId),
      binding,
    ]),
  );
  const seen = new Set();
  const bindings = [];
  for (const input of inputs ?? []) {
    const material = MATERIALS.find((item) => item.materialId === input.materialId);
    if (!material) return { error: failure(404, "MATERIAL_NOT_FOUND", "所选资料不存在。") };
    const targetId = input.targetType === "COURSE" ? null : input.targetId;
    const key = bindingKey(input.targetType, targetId, input.materialId);
    if (seen.has(key)) return { error: failure(400, "INVALID_BINDING", "资料绑定重复。") };
    seen.add(key);
    const previous = existing.get(key);
    if (!previous && material.restricted) {
      return { error: failure(409, "BINDING_RESTRICTED", "资料已限制关联。") };
    }
    bindings.push({
      bindingId: previous?.bindingId ?? randomUUID(),
      targetType: input.targetType,
      targetId,
      materialId: input.materialId,
      materialName: material.fileName,
      materialOpenable: true,
    });
  }
  return { bindings };
}

function handleBindingsUpdate(state, request) {
  const match = /^\/courses\/([^/]+)\/draft\/bindings$/.exec(request.path);
  if (!match || request.method !== "PUT") return undefined;
  const draft = state.drafts.get(decodeURIComponent(match[1]));
  if (!draft) return courseNotFound();
  if (request.body?.draftRevision !== draft.draftRevision) {
    return revisionConflict();
  }
  const resolved = resolveBindings(draft, request.body.bindings);
  if (resolved.error) return resolved.error;
  draft.bindings = resolved.bindings;
  draft.draftRevision += 1;
  return {
    status: 200,
    json: { draftRevision: draft.draftRevision, bindings: draft.bindings },
  };
}

function handleMaterialOptions(state, request) {
  const match = /^\/courses\/([^/]+)\/draft\/material-options$/.exec(request.path);
  if (!match || request.method !== "GET") return undefined;
  const draft = state.drafts.get(decodeURIComponent(match[1]));
  if (!draft) return courseNotFound();
  const query = request.query ?? {};
  if (query.contentId !== draft.contentId || Number(query.draftRevision) !== draft.draftRevision) {
    return revisionConflict();
  }
  const keyword = String(query.keyword ?? "").trim();
  const items = MATERIALS.filter(
    (material) => keyword === "" || material.fileName.includes(keyword),
  ).map(({ materialId, logicalFileId, fileName, mediaType }) => ({
    materialId,
    logicalFileId,
    fileName,
    mediaType,
  }));
  return {
    status: 200,
    json: { items, total: items.length, page: 1, size: 20 },
  };
}

function handleDraftReferencePreview(state, request) {
  const match = /^\/courses\/([^/]+)\/draft\/sections\/([^/]+)\/references\/([^/]+)\/preview$/.exec(
    request.path,
  );
  if (!match || request.method !== "GET") return undefined;
  const draft = state.drafts.get(decodeURIComponent(match[1]));
  if (!draft) return courseNotFound();
  const query = request.query ?? {};
  if (query.contentId !== draft.contentId || Number(query.draftRevision) !== draft.draftRevision) {
    return revisionConflict();
  }
  const sectionId = decodeURIComponent(match[2]);
  const referenceId = decodeURIComponent(match[3]);
  const body = state.bodies.get(sectionId);
  const reference = body?.references.find((item) => item.referenceId === referenceId);
  if (!reference) return failure(404, "REFERENCE_NOT_FOUND", "引用不存在。");
  const material = MATERIALS.find((item) => item.logicalFileId === reference.logicalFileId);
  if (!material || material.failPreview) {
    return failure(404, "MATERIAL_NOT_FOUND", "资料不可用。");
  }
  if (material.mediaType.startsWith("image/")) {
    return { status: 200, headers: { "content-type": "image/png" }, body: PNG_BYTES };
  }
  if (material.mediaType === "application/pdf") {
    return { status: 200, headers: { "content-type": "application/pdf" }, body: PDF_BYTES };
  }
  return {
    status: 200,
    headers: { "content-type": "application/octet-stream" },
    body: Buffer.from("download fixture"),
  };
}

function getSectionBody(state, courseId, sectionId) {
  const draft = state.drafts.get(courseId);
  if (!draft) return courseNotFound();
  const bodyData = state.bodies.get(sectionId);
  if (!bodyData) return failure(404, "SECTION_NOT_FOUND", "小节不存在。");
  return {
    status: 200,
    json: sectionBody(sectionId, draft.draftRevision, bodyData.bodyMarkdown, bodyData.references),
  };
}

function saveSectionBody(state, courseId, sectionId, body) {
  const draft = state.drafts.get(courseId);
  if (!draft) return courseNotFound();
  if (state.sectionSaveFailure) {
    const result = state.sectionSaveFailure;
    state.sectionSaveFailure = null;
    return result;
  }
  if (body?.draftRevision !== draft.draftRevision) {
    return revisionConflict();
  }
  const bodyMarkdown = String(body.bodyMarkdown ?? "");
  const references = body.references ?? [];
  state.bodies.set(sectionId, { bodyMarkdown, references });
  draft.draftRevision += 1;
  return {
    status: 200,
    json: sectionBody(sectionId, draft.draftRevision, bodyMarkdown, references),
  };
}

function handleSectionBody(state, request) {
  const match = /^\/courses\/([^/]+)\/draft\/sections\/([^/]+)\/body$/.exec(request.path);
  if (!match) return undefined;
  const courseId = decodeURIComponent(match[1]);
  const sectionId = decodeURIComponent(match[2]);
  if (request.method === "GET") return getSectionBody(state, courseId, sectionId);
  if (request.method === "PUT") return saveSectionBody(state, courseId, sectionId, request.body);
  return undefined;
}

function resolveTaxonomyRef(target, entries, clientRefs) {
  if (!target) return null;
  if (target.directoryId) return entries.find((entry) => entry.id === target.directoryId) ?? null;
  if (target.clientRef) return clientRefs.get(target.clientRef) ?? null;
  return null;
}

function applyDraftTaxonomy(state, draft, body) {
  const clientRefs = new Map();
  if (body.newCategory) {
    const entry = {
      id: randomUUID(),
      name: String(body.newCategory.name ?? ""),
      status: "PROPOSED",
      directoryRevision: 1,
    };
    state.categories.push(entry);
    clientRefs.set(body.newCategory.clientRef, entry);
  }
  for (const newTag of body.newTags ?? []) {
    const entry = {
      id: randomUUID(),
      name: String(newTag.name ?? ""),
      status: "PROPOSED",
      directoryRevision: 1,
    };
    state.tags.push(entry);
    clientRefs.set(newTag.clientRef, entry);
  }
  const category = resolveTaxonomyRef(body.category, state.categories, clientRefs);
  const tags = (body.tags ?? [])
    .map((target) => resolveTaxonomyRef(target, state.tags, clientRefs))
    .filter(Boolean);
  draft.taxonomy = {
    categoryId: category?.id ?? null,
    tagIds: [...new Set(tags.map((tag) => tag.id))],
    renameCategory: body.renameCategory ? { ...body.renameCategory } : null,
    renameTags: (body.renameTags ?? []).map((rename) => ({ ...rename })),
  };
  draft.draftRevision += 1;
  return { status: 200, json: taxonomyView(state, draft) };
}

function handleDraftTaxonomy(state, request) {
  const match = /^\/courses\/([^/]+)\/draft\/taxonomy$/.exec(request.path);
  if (!match || (request.method !== "GET" && request.method !== "PUT")) return undefined;
  const draft = state.drafts.get(decodeURIComponent(match[1]));
  if (!draft) return courseNotFound();
  if (request.method === "GET") return { status: 200, json: taxonomyView(state, draft) };
  if (request.body?.draftRevision !== draft.draftRevision) {
    return revisionConflict();
  }
  return applyDraftTaxonomy(state, draft, request.body);
}

function handleReviewSubmission(state, request) {
  const match = /^\/courses\/([^/]+)\/review-requests$/.exec(request.path);
  if (!match || request.method !== "POST") return undefined;
  const draft = state.drafts.get(decodeURIComponent(match[1]));
  if (!draft) return courseNotFound();
  if (draft.openReviewRequest) {
    return failure(409, "REVIEW_REQUEST_EXISTS", "已有待审核申请。");
  }
  if (request.body?.draftRevision !== draft.draftRevision) {
    return failure(409, "DRAFT_REVISION_STALE", "草稿版本已变化。");
  }
  const requestId = randomUUID();
  const view = {
    requestId,
    courseId: draft.courseId,
    type: request.body.type,
    status: "OPEN",
    targetRevision: request.body.draftRevision,
    applicant: TEACHER,
    submittedAt: NOW,
    precheck: clone(state.submissionPrecheck),
  };
  draft.openReviewRequest = {
    requestId,
    type: request.body.type,
    targetRevision: request.body.draftRevision,
    submittedAt: NOW,
  };
  state.reviews.set(requestId, view);
  return { status: 201, json: view };
}

function handleOfflineSubmission(state, request) {
  const match = /^\/courses\/([^/]+)\/offline-requests$/.exec(request.path);
  if (!match || request.method !== "POST") return undefined;
  const draft = state.drafts.get(decodeURIComponent(match[1]));
  if (!draft) return courseNotFound();
  if (!draft.published) {
    return failure(409, "COURSE_NOT_PUBLISHED", "课程尚未上线。");
  }
  if (draft.pendingOfflineRequest) {
    return failure(409, "REVIEW_REQUEST_EXISTS", "已有待审核下线申请。");
  }
  const requestId = randomUUID();
  draft.pendingOfflineRequest = { requestId, submittedAt: NOW };
  const view = {
    requestId,
    courseId: draft.courseId,
    type: "OFFLINE",
    status: "OPEN",
    targetRevision: null,
    applicant: TEACHER,
    reason: String(request.body?.reason ?? ""),
    submittedAt: NOW,
  };
  state.reviews.set(requestId, view);
  return { status: 201, json: view };
}

function withdrawOpenRequest(state, draft, requestId) {
  const open = draft.openReviewRequest;
  if (open?.requestId !== requestId) return undefined;
  const current = state.reviews.get(requestId) ?? {
    requestId,
    courseId: draft.courseId,
    type: open.type,
    status: "OPEN",
    targetRevision: open.targetRevision,
    applicant: TEACHER,
    submittedAt: open.submittedAt,
  };
  draft.openReviewRequest = null;
  const view = { ...current, status: "WITHDRAWN" };
  state.reviews.set(requestId, view);
  return { status: 200, json: view };
}

function withdrawOfflineRequest(state, draft, requestId) {
  const pending = draft.pendingOfflineRequest;
  if (pending?.requestId !== requestId) return undefined;
  const current = state.reviews.get(requestId) ?? {
    requestId,
    courseId: draft.courseId,
    type: "OFFLINE",
    status: "OPEN",
    targetRevision: null,
    applicant: TEACHER,
    submittedAt: pending.submittedAt,
  };
  draft.pendingOfflineRequest = null;
  const view = { ...current, status: "WITHDRAWN" };
  state.reviews.set(requestId, view);
  return { status: 200, json: view };
}

function handleWithdraw(state, request) {
  const match = /^\/review-requests\/([^/]+)\/withdraw$/.exec(request.path);
  if (!match || request.method !== "POST") return undefined;
  const requestId = decodeURIComponent(match[1]);
  for (const draft of state.drafts.values()) {
    const open = withdrawOpenRequest(state, draft, requestId);
    if (open) return open;
    const offline = withdrawOfflineRequest(state, draft, requestId);
    if (offline) return offline;
  }
  return failure(404, "REVIEW_REQUEST_NOT_FOUND", "申请不存在。");
}

const routeHandlers = [
  (state, request) =>
    request.path === "/me/courses" && request.method === "GET"
      ? listCourses(state, request.query)
      : undefined,
  (state, request) =>
    request.path === "/courses" && request.method === "POST"
      ? createCourse(state, request.body)
      : undefined,
  (state, request) =>
    request.path === "/course-taxonomy" && request.method === "GET"
      ? listTaxonomyChoices(state, request.query)
      : undefined,
  handleDraftRoot,
  (state, request) =>
    handleCoverRequest(state, request, {
      failure,
      courseNotFound,
      revisionConflict,
      now: NOW,
      pngBytes: PNG_BYTES,
    }),
  handleStructureUpdate,
  handleBindingsUpdate,
  handleMaterialOptions,
  handleDraftReferencePreview,
  handleSectionBody,
  handleDraftTaxonomy,
  handleReviewSubmission,
  handleOfflineSubmission,
  handleWithdraw,
];

function handleRequest(state, request) {
  for (const handler of routeHandlers) {
    const result = handler(state, request);
    if (result) return result;
  }
  return undefined;
}

async function attachDouble(page, state, handle) {
  await page.route(`${coverStorageOrigin}/course-cover-upload/*`, async (route) => {
    const request = route.request();
    const headers = {
      "access-control-allow-origin": "*",
      "access-control-allow-methods": "PUT",
      "access-control-allow-headers": "content-type",
    };
    if (request.method() === "OPTIONS") {
      await route.fulfill({ status: 204, headers });
      return;
    }
    const path = new URL(request.url()).pathname;
    const result = handle({ method: request.method(), path });
    await route.fulfill({ ...result, headers });
  });
  await page.route(
    /\/api\/v1\/(?:me\/courses|courses(?:\/.*)?|course-taxonomy|review-requests\/[^/]+\/withdraw)(?:\?.*)?$/u,
    async (route) => {
      const request = route.request();
      const url = new URL(request.url());
      const path = url.pathname.slice("/api/v1".length);
      const raw = request.postData();
      let body;
      if (raw) {
        try {
          body = JSON.parse(raw);
        } catch {
          body = undefined;
        }
      }
      const result = handle({
        method: request.method(),
        path,
        query: Object.fromEntries(url.searchParams),
        body,
      });
      if (!result) {
        await route.fallback();
        return;
      }
      await route.fulfill(result);
    },
  );
}

export function createCourseAuthoringDouble() {
  const state = createState();
  const handle = (request) => handleRequest(state, request);

  return {
    state,
    attach: (page) => attachDouble(page, state, handle),
    courseIds: { draft: COURSE_ID, published: PUBLISHED_COURSE_ID },
    sectionId: SECTION_ID,
    sectionTwoId: SECTION_TWO_ID,
    materials: clone(MATERIALS),
    /** Marks the published course's latest candidate publication as failed. */
    setPublicationFailed(failureCode = "INDEX_EXECUTION_FAILED") {
      const draft = state.drafts.get(PUBLISHED_COURSE_ID);
      draft.publication = {
        candidateContentId: "99999999-9999-4999-8999-999999999992",
        status: "FAILED",
        failureCode,
        attempt: 1,
      };
    },
    setPublicationInvalidated(failureCode = "BINDING_MATERIAL_NOT_AVAILABLE") {
      const draft = state.drafts.get(PUBLISHED_COURSE_ID);
      draft.publication = {
        candidateContentId: "99999999-9999-4999-8999-999999999993",
        status: "INVALIDATED",
        failureCode,
        attempt: 1,
      };
    },
    setSubmissionPrecheck(items) {
      state.submissionPrecheck = clone(items);
    },
    setMaterialStates(states) {
      state.materialStates = new Map(states.map((item) => [item.materialId, clone(item)]));
    },
    bindAllMaterials() {
      const draft = state.drafts.get(COURSE_ID);
      draft.bindings = MATERIALS.map((material, index) => ({
        bindingId: `33333333-3333-4333-8333-33333333333${index + 1}`,
        targetType: "COURSE",
        targetId: null,
        materialId: material.materialId,
        materialName: material.fileName,
        materialOpenable: true,
      }));
    },
    failNextSectionSave() {
      state.sectionSaveFailure = failure(401, "AUTHENTICATION_REQUIRED", "需要登录。");
    },
    /** Makes the next draft save fail once with DRAFT_REVISION_CONFLICT. */
    conflictNextSave() {
      state.conflictNextSave = true;
    },
    /** Simulates another editor saving and advancing the draft revision. */
    bumpRevision(courseId = COURSE_ID, by = 1) {
      const draft = state.drafts.get(courseId);
      draft.draftRevision += by;
      return draft.draftRevision;
    },
    handleRequest: handle,
  };
}
