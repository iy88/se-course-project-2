const API_PREFIX = "/api/v1";

export const MATERIAL_IDS = {
  available: "11111111-1111-4111-8111-111111111111",
  pending: "22222222-2222-4222-8222-222222222222",
  failed: "33333333-3333-4333-8333-333333333333",
  versionAvailable: "41111111-1111-4111-8111-111111111111",
  versionPending: "42222222-2222-4222-8222-222222222222",
  versionFailed: "43333333-3333-4333-8333-333333333333",
  pendingRequest: "51111111-1111-4111-8111-111111111111",
  fileAvailable: "61111111-1111-4111-8111-111111111111",
  filePending: "62222222-2222-4222-8222-222222222222",
  fileFailed: "63333333-3333-4333-8333-333333333333",
  maintainer: "71111111-1111-4111-8111-111111111111",
};

const now = "2026-12-11T04:25:00Z";

function json(status, body) {
  return { status, json: body };
}

function failure(status, code) {
  return json(status, { code, message: code });
}

function fileView(fileId, fileName, extractionState) {
  return {
    fileId,
    fileName,
    mediaType: "application/pdf",
    sizeBytes: 2048,
    uploadState: "CONFIRMED",
    extractionState,
  };
}

function managementView(state, materialId) {
  const base = {
    materialId,
    name: "示例讲义",
    maintainer: { accountId: MATERIAL_IDS.maintainer, displayName: "示例教师" },
    restrictNewBinding: false,
    currentAvailableVersionId: null,
    versions: [],
    openTakedownRequest: state.takedown,
  };
  if (materialId === MATERIAL_IDS.available) {
    return {
      ...base,
      currentAvailableVersionId: MATERIAL_IDS.versionAvailable,
      versions: [
        {
          versionId: MATERIAL_IDS.versionAvailable,
          versionNo: 1,
          status: "AVAILABLE",
          versionNote: "初版",
          submittedAt: now,
          effectiveAt: now,
          fileSetFingerprint: "fp-1",
          review: {
            decision: "APPROVE",
            reason: null,
            reviewer: { accountId: MATERIAL_IDS.maintainer, displayName: "管理员" },
            decidedAt: now,
          },
          file: fileView(MATERIAL_IDS.fileAvailable, "示例讲义.pdf", "READY"),
        },
      ],
    };
  }
  const pending = materialId === MATERIAL_IDS.pending;
  const versionId = pending ? MATERIAL_IDS.versionPending : MATERIAL_IDS.versionFailed;
  const fileId = pending ? MATERIAL_IDS.filePending : MATERIAL_IDS.fileFailed;
  return {
    ...base,
    versions: [
      {
        versionId,
        versionNo: 1,
        status: "PENDING_REVIEW",
        versionNote: pending ? "待审版本" : "提取失败的版本",
        submittedAt: now,
        effectiveAt: null,
        fileSetFingerprint: pending ? "fp-1" : null,
        review: null,
        file: fileView(
          fileId,
          "示例讲义.pdf",
          pending ? "READY" : (state.extraction[versionId] ?? "FAILED"),
        ),
      },
    ],
  };
}

function workbenchRow(
  materialId,
  name,
  versionId,
  versionStatus,
  activeVersionId,
  activeVersionNo,
) {
  return {
    materialId,
    name,
    versionId,
    versionStatus,
    activeVersionId,
    activeVersionNo,
    updatedAt: now,
  };
}

function impactBody(state) {
  return {
    fingerprint: state.impact,
    targetVersionId: MATERIAL_IDS.versionAvailable,
    targetVersionNo: 1,
    publishedCourses: [
      {
        courseId: MATERIAL_IDS.maintainer,
        courseName: "示例课程",
        publishedContentId: MATERIAL_IDS.fileAvailable,
        bindings: [{ targetType: "SECTION", targetId: null }],
      },
    ],
    draftOnlyCourses: [],
    computedAt: now,
  };
}

function parseBody(request) {
  try {
    return request.postData() ? JSON.parse(request.postData()) : undefined;
  } catch {
    return undefined;
  }
}

async function listRoutes(route, context) {
  if (context.path === "/materials/management") {
    await route.fulfill(
      json(200, {
        items: [
          workbenchRow(
            MATERIAL_IDS.available,
            "示例讲义",
            MATERIAL_IDS.versionAvailable,
            "AVAILABLE",
            MATERIAL_IDS.versionAvailable,
            1,
          ),
          workbenchRow(
            MATERIAL_IDS.pending,
            "待审讲义",
            MATERIAL_IDS.versionPending,
            "PENDING_REVIEW",
            null,
            null,
          ),
        ],
        total: 2,
        page: Number(context.url.searchParams.get("page") ?? 1),
        size: Number(context.url.searchParams.get("size") ?? 20),
      }),
    );
    return true;
  }
  if (context.path === "/admin/material-reviews") {
    await route.fulfill(
      json(200, {
        items: [
          workbenchRow(
            MATERIAL_IDS.pending,
            "待审讲义",
            MATERIAL_IDS.versionPending,
            "PENDING_REVIEW",
            null,
            null,
          ),
          workbenchRow(
            MATERIAL_IDS.failed,
            "提取失败讲义",
            MATERIAL_IDS.versionFailed,
            "PENDING_REVIEW",
            null,
            null,
          ),
        ],
        total: 2,
        page: 1,
        size: 20,
      }),
    );
    return true;
  }
  return false;
}

async function managementRoute(route, context, state) {
  const match = /^\/materials\/([^/]+)\/management$/u.exec(context.path);
  if (!match || context.method !== "GET") return false;
  await route.fulfill(json(200, managementView(state, match[1])));
  return true;
}

async function takedownImpactRoute(route, context, state, match) {
  if (!match) return false;
  await route.fulfill(json(200, impactBody(state)));
  return true;
}

async function takedownRequestRoute(route, context, state) {
  if (!/^\/materials\/[^/]+\/takedown-requests$/u.test(context.path) || context.method !== "POST") {
    return false;
  }
  state.takedown = {
    requestId: MATERIAL_IDS.pendingRequest,
    status: "OPEN",
    submittedAt: now,
    targetVersionId: MATERIAL_IDS.versionAvailable,
  };
  await route.fulfill(
    json(201, {
      request: {
        requestId: MATERIAL_IDS.pendingRequest,
        materialId: MATERIAL_IDS.available,
        targetVersionId: MATERIAL_IDS.versionAvailable,
        status: "OPEN",
        reason: context.body?.reason ?? "",
      },
      impact: impactBody(state),
    }),
  );
  return true;
}

async function takedownConfirmationRoute(route, context) {
  if (!/^\/takedown-requests\/[^/]+\/confirmation$/u.test(context.path)) return false;
  await route.fulfill(
    json(200, {
      requestId: MATERIAL_IDS.pendingRequest,
      materialId: MATERIAL_IDS.available,
      targetVersionId: MATERIAL_IDS.versionAvailable,
      status: "OPEN",
      reason: "内容过时",
      impactConfirmedVersionId: MATERIAL_IDS.versionAvailable,
      impactConfirmedAt: now,
    }),
  );
  return true;
}

async function takedownDecisionRoute(route, context, state) {
  if (!/^\/takedown-requests\/[^/]+\/decisions$/u.test(context.path)) return false;
  state.decisions += 1;
  // The first decision is refused because the impact moved on; the second one succeeds.
  if (state.decisions === 1) {
    state.impact = "fp-2";
    await route.fulfill(failure(409, "IMPACT_CHANGED"));
    return true;
  }
  state.takedown = null;
  await route.fulfill(
    json(200, {
      requestId: MATERIAL_IDS.pendingRequest,
      materialId: MATERIAL_IDS.available,
      targetVersionId: MATERIAL_IDS.versionAvailable,
      status: "APPROVED",
      reason: "内容过时",
      affectedCourses: [],
    }),
  );
  return true;
}

async function takedownWithdrawRoute(route, context, state) {
  if (!/^\/takedown-requests\/[^/]+\/withdraw$/u.test(context.path)) return false;
  state.takedown = null;
  await route.fulfill(
    json(200, {
      requestId: MATERIAL_IDS.pendingRequest,
      materialId: MATERIAL_IDS.available,
      targetVersionId: MATERIAL_IDS.versionAvailable,
      status: "WITHDRAWN",
      reason: "内容过时",
    }),
  );
  return true;
}

async function reviewDecisionRoute(route, context, state) {
  if (!/^\/material-reviews\/[^/]+\/decision$/u.test(context.path)) return false;
  await route.fulfill(json(200, managementView(state, MATERIAL_IDS.pending)));
  return true;
}

async function extractionRetryRoute(route, context, state) {
  if (!/^\/material-versions\/[^/]+\/extraction\/retry$/u.test(context.path)) return false;
  const versionId = context.path.split("/")[2];
  state.extraction[versionId] = "READY";
  await route.fulfill(
    json(202, {
      versionId,
      status: "WAITING",
      fileSetFingerprint: "fp-1",
      attempt: 2,
      extractorName: "fixture",
      extractorVersion: "1",
      blockCount: 1,
      charCount: 10,
      blocks: [],
      warnings: [],
    }),
  );
  return true;
}

async function versionSubmitRoute(route, context) {
  if (!/^\/material-versions\/[^/]+\/submit$/u.test(context.path)) return false;
  const versionId = context.path.split("/")[2];
  await route.fulfill(
    json(200, {
      versionId,
      materialId: MATERIAL_IDS.pending,
      versionNo: 1,
      status: "PENDING_REVIEW",
      versionNote: "初版",
      fileSetFingerprint: null,
      file: null,
      canSubmit: false,
      submitBlockers: [],
    }),
  );
  return true;
}

async function createMaterialRoute(route, context, state) {
  if (context.path !== "/materials" || context.method !== "POST") return false;
  state.created += 1;
  const suffix = String(state.created).padStart(12, "0");
  const materialId = `81111111-1111-4111-8111-${suffix}`;
  const versionId = `82222222-2222-4222-8222-${suffix}`;
  const fileId = `83333333-3333-4333-8333-${suffix}`;
  await route.fulfill(
    json(201, {
      materialId,
      versionId,
      upload: {
        fileId,
        fileName: context.body?.file?.fileName ?? "file.pdf",
        uploadId: `84444444-4444-4444-8444-${suffix}`,
        putUrl: `https://storage.example.test/put/${fileId}`,
        requiredHeaders: { "Content-Type": "application/pdf" },
        expiresAt: now,
      },
    }),
  );
  return true;
}

async function issueFileRoute(route, context) {
  const match = /^\/material-versions\/([^/]+)\/files$/u.exec(context.path);
  if (!match) return false;
  await route.fulfill(
    json(201, {
      fileId: MATERIAL_IDS.filePending,
      fileName: context.body?.fileName ?? "file.pdf",
      uploadId: MATERIAL_IDS.filePending,
      putUrl: `https://storage.example.test/put/${match[1]}`,
      requiredHeaders: {},
      expiresAt: now,
    }),
  );
  return true;
}

async function confirmFileRoute(route, context) {
  if (!/^\/material-files\/[^/]+\/confirm$/u.test(context.path)) return false;
  const fileId = context.path.split("/")[2];
  await route.fulfill(
    json(200, {
      fileId,
      objectId: fileId,
      uploadState: "CONFIRMED",
      extractionState: "WAITING",
    }),
  );
  return true;
}

async function routeMaterial(route, context, state) {
  const handlers = [
    (target, info) => listRoutes(target, info),
    (target, info) => managementRoute(target, info, state),
    (target, info) =>
      takedownImpactRoute(
        target,
        info,
        state,
        /^\/materials\/([^/]+)\/takedown-requests\/([^/]+)\/impact$/u.exec(info.path),
      ),
    (target, info) => takedownRequestRoute(target, info, state),
    (target, info) => takedownConfirmationRoute(target, info),
    (target, info) => takedownDecisionRoute(target, info, state),
    (target, info) => takedownWithdrawRoute(target, info, state),
    (target, info) => reviewDecisionRoute(target, info, state),
    (target, info) => extractionRetryRoute(target, info, state),
    (target, info) => versionSubmitRoute(target, info),
    (target, info) => createMaterialRoute(target, info, state),
    (target, info) => issueFileRoute(target, info),
    (target, info) => confirmFileRoute(target, info),
  ];
  for (const handler of handlers) {
    if (await handler(route, context)) return;
  }
  await route.fallback();
}

/**
 * Serves the material endpoints the management page uses. It answers only material paths and lets
 * every other request fall through to the account double installed by `mockAdminApi`.
 */
export async function mockMaterialApi(target) {
  const state = {
    extraction: {},
    takedown: null,
    impact: "fp-1",
    decisions: 0,
    created: 0,
  };
  await target.route("**/api/v1/**", async (route) => {
    const request = route.request();
    const url = new URL(request.url());
    const context = {
      path: url.pathname.startsWith(API_PREFIX)
        ? url.pathname.slice(API_PREFIX.length)
        : url.pathname,
      method: request.method(),
      body: parseBody(request),
      url,
    };
    await routeMaterial(route, context, state);
  });
  return state;
}
