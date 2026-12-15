import assert from "node:assert/strict";
import { test } from "node:test";
import axios, { AxiosError } from "axios";
import { ApiError, createApiClient } from "../src/index.ts";
import { materialMethods } from "../src/material.ts";

/** The management app composes the material module onto the shared client. */
function materialClient() {
  return materialMethods(createApiClient().request);
}

const id = (n) => `00000000-0000-4000-8000-${String(n).padStart(12, "0")}`;

const ticket = {
  fileId: id(16),
  fileName: "sample.pdf",
  uploadId: id(25),
  putUrl: "https://oss.example.test/private/sample.pdf",
  requiredHeaders: { "Content-Type": "application/pdf" },
  expiresAt: "2026-12-11T04:25:00Z",
};

const version = {
  versionId: id(11),
  materialId: id(4),
  versionNo: 0,
  status: "EDITING",
  versionNote: "初版",
  fileSetFingerprint: null,
  file: null,
  canSubmit: false,
  submitBlockers: [],
};

const takedown = {
  requestId: id(18),
  materialId: id(4),
  targetVersionId: id(11),
  status: "OPEN",
  reason: "内容过时",
};

/** Captures every request the client would send and answers with the given status and body. */
function mockTransport(t, responder) {
  const adapter = t.mock.fn(async (config) => {
    const reply = responder(config);
    if (reply.status >= 400) {
      throw new AxiosError("HTTP failure", undefined, config, undefined, {
        status: reply.status,
        headers: reply.headers ?? {},
        config,
        data: reply.data,
      });
    }
    return { data: reply.data, status: reply.status, headers: reply.headers ?? {}, config };
  });
  t.mock.method(
    axios,
    "create",
    (config) => new axios.Axios({ ...axios.defaults, ...config, adapter }),
  );
  return adapter;
}

function created(fileId = ticket.fileId) {
  return { materialId: id(4), versionId: id(11), upload: { ...ticket, fileId } };
}

test("material creation posts one file with a caller idempotency key and returns 201", async (t) => {
  const adapter = mockTransport(t, () => ({ status: 201, data: created() }));
  const materials = materialClient();
  const body = {
    name: "课程讲义",
    versionNote: "初版",
    file: {
      fileName: "sample.pdf",
      mediaType: "application/pdf",
      sizeBytes: 2048,
      checksumAlgorithm: "SHA-256",
      checksum: "aa",
    },
  };
  const result = await materials.createMaterial(body, "material-key");
  assert.equal(result.upload.fileId, ticket.fileId);

  const config = adapter.mock.calls[0].arguments[0];
  assert.equal(config.method, "post");
  assert.equal(config.url, "/materials");
  assert.deepEqual(JSON.parse(config.data), body);
  assert.equal(config.headers.get("Idempotency-Key"), "material-key");
  // Session writes rely on the shared cookie-to-header CSRF mode.
  assert.equal(config.withXSRFToken, true);
  assert.equal(config.xsrfHeaderName, "X-CSRF-Token");
  assert.equal(config.baseURL, "/api/v1");

  const withoutKey = await materials.createMaterial(body);
  assert.equal(adapter.mock.calls[1].arguments[0].headers.has("Idempotency-Key"), false);
  assert.equal(withoutKey.materialId, id(4));
});

test("version, file and confirmation calls follow the published paths", async (t) => {
  const adapter = mockTransport(t, (config) => {
    if (config.url.endsWith("/confirm")) {
      return {
        status: 200,
        data: {
          fileId: ticket.fileId,
          objectId: id(26),
          uploadState: "CONFIRMED",
          extractionState: "WAITING",
        },
      };
    }
    if (config.url.endsWith("/files")) return { status: 201, data: ticket };
    return { status: 201, data: { ...version, upload: ticket } };
  });
  const materials = materialClient();
  const file = {
    fileName: "sample.pdf",
    mediaType: "application/pdf",
    sizeBytes: 2048,
    checksumAlgorithm: "SHA-256",
    checksum: "bb",
  };

  const next = await materials.createMaterialVersion(id(4), { versionNote: "第二版", file });
  assert.equal(next.upload.uploadId, ticket.uploadId);
  assert.equal(adapter.mock.calls[0].arguments[0].url, `/materials/${id(4)}/versions`);

  const replacement = await materials.issueMaterialFile(id(11), { ...file, replaceFileId: id(16) });
  assert.equal(replacement.putUrl, ticket.putUrl);
  assert.equal(adapter.mock.calls[1].arguments[0].url, `/material-versions/${id(11)}/files`);

  const confirmed = await materials.confirmMaterialUpload(ticket.fileId, { uploadId: id(25) });
  assert.equal(confirmed.uploadState, "CONFIRMED");
  const confirmRequest = adapter.mock.calls[2].arguments[0];
  assert.equal(confirmRequest.url, `/material-files/${ticket.fileId}/confirm`);
  assert.deepEqual(JSON.parse(confirmRequest.data), { uploadId: id(25) });
});

test("submission keeps the optional body and idempotency key independent", async (t) => {
  const adapter = mockTransport(t, () => ({
    status: 200,
    data: { ...version, status: "PENDING_REVIEW" },
  }));
  const materials = materialClient();
  await materials.submitMaterialVersion(id(11), undefined, "submit-key");
  await materials.submitMaterialVersion(id(11), { feedbackId: id(31) });
  const first = adapter.mock.calls[0].arguments[0];
  assert.equal(first.url, `/material-versions/${id(11)}/submit`);
  assert.equal(first.data, undefined);
  assert.equal(first.headers.get("Idempotency-Key"), "submit-key");
  const second = adapter.mock.calls[1].arguments[0];
  assert.deepEqual(JSON.parse(second.data), { feedbackId: id(31) });
  assert.equal(second.headers.has("Idempotency-Key"), false);

  const withdrawn = await materials.withdrawMaterialVersion(id(11), { reason: "内容有误" });
  assert.equal(withdrawn.status, "PENDING_REVIEW");
  assert.equal(adapter.mock.calls[2].arguments[0].method, "post");
});

test("workbench and review queues send only the filters the operator chose", async (t) => {
  const adapter = mockTransport(t, () => ({
    status: 200,
    data: { items: [], total: 0, page: 1, size: 20 },
  }));
  const materials = materialClient();
  await materials.listMyManagedMaterials(1, 20);
  await materials.listMaterialReviewQueue(2, 10, "  讲义  ", "PENDING_REVIEW");
  assert.equal(adapter.mock.calls[0].arguments[0].url, "/materials/management");
  assert.deepEqual(adapter.mock.calls[0].arguments[0].params, { page: 1, size: 20 });
  assert.equal(adapter.mock.calls[1].arguments[0].url, "/admin/material-reviews");
  assert.deepEqual(adapter.mock.calls[1].arguments[0].params, {
    page: 2,
    size: 10,
    keyword: "讲义",
    status: "PENDING_REVIEW",
  });
});

test("review and takedown decisions carry their reasons and fingerprints", async (t) => {
  const adapter = mockTransport(t, (config) => {
    if (config.url.includes("/decisions")) {
      return { status: 200, data: { ...takedown, status: "APPROVED", affectedCourses: [] } };
    }
    if (config.url.includes("/material-reviews/")) {
      return { status: 200, data: { materialId: id(4), name: "讲义" } };
    }
    return { status: 200, data: takedown };
  });
  const materials = materialClient();
  await materials.decideMaterialReview(id(11), { decision: "REJECT", reason: "提取结果不可读" });
  const review = adapter.mock.calls[0].arguments[0];
  assert.equal(review.url, `/material-reviews/${id(11)}/decision`);
  assert.deepEqual(JSON.parse(review.data), { decision: "REJECT", reason: "提取结果不可读" });

  await materials.confirmMaterialTakedown(id(18), { fingerprint: "fp-1" });
  await materials.decideMaterialTakedown(id(18), {
    decision: "APPROVE",
    reason: "已核对影响",
    fingerprint: "fp-1",
  });
  assert.equal(adapter.mock.calls[1].arguments[0].url, `/takedown-requests/${id(18)}/confirmation`);
  const decision = adapter.mock.calls[2].arguments[0];
  assert.equal(decision.url, `/takedown-requests/${id(18)}/decisions`);
  assert.deepEqual(JSON.parse(decision.data), {
    decision: "APPROVE",
    reason: "已核对影响",
    fingerprint: "fp-1",
  });
});

test("takedown requests return the impact and read it back without writing", async (t) => {
  const impact = {
    fingerprint: "fp-1",
    targetVersionId: id(11),
    targetVersionNo: 1,
    publishedCourses: [],
    draftOnlyCourses: [],
    computedAt: "2026-12-11T04:25:00Z",
  };
  const adapter = mockTransport(t, (config) => {
    if (config.url.endsWith("/withdraw")) {
      return { status: 200, data: { ...takedown, status: "WITHDRAWN" } };
    }
    if (config.method === "post") return { status: 201, data: { request: takedown, impact } };
    return { status: 200, data: impact };
  });
  const materials = materialClient();
  const accepted = await materials.requestMaterialTakedown(id(4), { reason: "内容过时" });
  assert.equal(accepted.impact.fingerprint, "fp-1");
  assert.equal(adapter.mock.calls[0].arguments[0].url, `/materials/${id(4)}/takedown-requests`);

  const read = await materials.getMaterialTakedownImpact(id(4), id(18));
  assert.equal(read.fingerprint, "fp-1");
  const impactRequest = adapter.mock.calls[1].arguments[0];
  assert.equal(impactRequest.method, "get");
  assert.equal(impactRequest.url, `/materials/${id(4)}/takedown-requests/${id(18)}/impact`);

  const withdrawn = await materials.withdrawMaterialTakedown(id(18));
  assert.equal(withdrawn.requestId, id(18));
  assert.equal(adapter.mock.calls[2].arguments[0].url, `/takedown-requests/${id(18)}/withdraw`);
});

test("management, maintainer and restriction calls use PUT and keep the view shapes", async (t) => {
  const adapter = mockTransport(t, (config) => {
    if (config.url.endsWith("/maintainer")) {
      return {
        status: 200,
        data: { materialId: id(4), maintainer: { accountId: id(2), displayName: "教师" } },
      };
    }
    if (config.url.endsWith("/restriction")) {
      return { status: 200, data: { materialId: id(4), restrictNewBinding: true } };
    }
    return {
      status: 200,
      data: {
        materialId: id(4),
        name: "讲义",
        maintainer: null,
        restrictNewBinding: false,
        currentAvailableVersionId: null,
        versions: [],
        openTakedownRequest: null,
      },
    };
  });
  const materials = materialClient();
  const management = await materials.getMaterialManagement(id(4));
  assert.equal(management.materialId, id(4));
  assert.equal(adapter.mock.calls[0].arguments[0].url, `/materials/${id(4)}/management`);

  const maintainer = await materials.changeMaterialMaintainer(id(4), {
    accountId: id(2),
    reason: "原维护人离职",
  });
  assert.equal(maintainer.maintainer.accountId, id(2));
  assert.equal(adapter.mock.calls[1].arguments[0].method, "put");

  const restriction = await materials.setMaterialRestriction(id(4), { restrictNewBinding: true });
  assert.equal(restriction.restrictNewBinding, true);
  assert.equal(adapter.mock.calls[2].arguments[0].url, `/materials/${id(4)}/restriction`);
});

test("extraction retry accepts both 202 and 200 answers and reads blocks by version", async (t) => {
  let status = 202;
  const extraction = {
    versionId: id(11),
    status: "WAITING",
    fileSetFingerprint: null,
    attempt: 1,
    extractorName: null,
    extractorVersion: null,
    blockCount: 0,
    charCount: 0,
    blocks: [],
    warnings: [],
  };
  const adapter = mockTransport(t, () => ({ status, data: extraction }));
  const materials = materialClient();
  const accepted = await materials.retryMaterialExtraction(id(11));
  assert.equal(accepted.status, "WAITING");
  assert.equal(
    adapter.mock.calls[0].arguments[0].url,
    `/material-versions/${id(11)}/extraction/retry`,
  );

  status = 200;
  const replayed = await materials.retryMaterialExtraction(id(11), { fileId: id(16) });
  assert.equal(replayed.attempt, 1);
  assert.deepEqual(JSON.parse(adapter.mock.calls[1].arguments[0].data), { fileId: id(16) });

  const read = await materials.getMaterialExtraction(id(4), id(11));
  assert.equal(read.versionId, id(11));
  const request = adapter.mock.calls[2].arguments[0];
  assert.equal(request.url, `/materials/${id(4)}/extraction`);
  assert.deepEqual(request.params, { versionId: id(11) });
});

test("publication retry posts a required idempotency key and returns the accepted attempt", async (t) => {
  const adapter = mockTransport(t, () => ({
    status: 202,
    data: { candidateId: id(45), publicationEpoch: 0, attempt: 1 },
  }));
  const materials = materialClient();
  const accepted = await materials.retryMaterialPublication(id(11), "publication-key");
  assert.equal(accepted.attempt, 1);
  const request = adapter.mock.calls[0].arguments[0];
  assert.equal(request.url, `/admin/material-publications/${id(11)}/retry`);
  assert.equal(request.headers.get("Idempotency-Key"), "publication-key");
});

test("a preview hands back the same-origin entry instead of fetching the 302", async (t) => {
  const adapter = mockTransport(t, () => ({ status: 200, data: {} }));
  const materials = materialClient();
  const url = materials.previewManagedMaterial(id(11), id(16));
  assert.equal(url, `/api/v1/material-versions/${id(11)}/preview?fileId=${id(16)}`);
  assert.equal(adapter.mock.callCount(), 0);
  assert.throws(() => materials.previewManagedMaterial("..", id(16)), TypeError);
});

test("draft material options check the draft and keep only logical files", async (t) => {
  const adapter = mockTransport(t, () => ({
    status: 200,
    data: {
      items: [
        {
          materialId: id(4),
          logicalFileId: id(16),
          fileName: "notes.pdf",
          mediaType: "application/pdf",
        },
      ],
      total: 1,
      page: 1,
      size: 20,
    },
  }));
  const materials = materialClient();
  const page = await materials.listBindableDraftMaterials(id(2), id(3), 7, "  notes  ", 1, 20);
  assert.equal(page.items[0].logicalFileId, id(16));
  const request = adapter.mock.calls[0].arguments[0];
  assert.equal(request.url, `/courses/${id(2)}/draft/material-options`);
  assert.deepEqual(request.params, {
    contentId: id(3),
    draftRevision: 7,
    keyword: "notes",
    page: 1,
    size: 20,
  });
  assert.throws(() => materials.listBindableDraftMaterials(id(2), id(3), -1), TypeError);
  assert.throws(() => materials.listBindableDraftMaterials("..", id(3), 0), TypeError);
});

test("material conflicts surface the published code and status", async (t) => {
  const cases = [
    { status: 409, code: "IMPACT_CHANGED" },
    { status: 409, code: "TAKEDOWN_REQUEST_EXISTS" },
    { status: 409, code: "EXTRACTION_NOT_READY" },
    { status: 409, code: "CANDIDATE_ALREADY_EXISTS" },
    { status: 409, code: "UPLOAD_MISMATCH" },
    { status: 503, code: "STORAGE_UNAVAILABLE" },
  ];
  let current = cases[0];
  mockTransport(t, () => ({
    status: current.status,
    data: { code: current.code, message: "refused", traceId: id(90) },
  }));
  const materials = materialClient();
  for (const entry of cases) {
    current = entry;
    await assert.rejects(
      materials.confirmMaterialTakedown(id(18), { fingerprint: "fp" }),
      (error) => {
        assert.ok(error instanceof ApiError);
        assert.equal(error.status, entry.status);
        assert.equal(error.code, entry.code);
        assert.equal(error.traceId, id(90));
        return true;
      },
    );
  }
  assert.throws(() => materials.getMaterialManagement("not-a-uuid"), TypeError);
});
