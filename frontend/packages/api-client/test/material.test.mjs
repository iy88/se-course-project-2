import { writesPending } from "../src/write-activity.ts";
import assert from "node:assert/strict";
import { test } from "node:test";
import axios, { AxiosError } from "axios";
import { ApiError, createApiClient } from "../src/index.ts";
import { materialMethods, uploadAndConfirmMaterial } from "../src/material.ts";
import { putObject } from "../src/object-upload.ts";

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

class FakeXMLHttpRequest {
  constructor() {
    this.upload = {};
    this.method = "";
    this.url = undefined;
    this.headers = {};
    this.withCredentials = true;
    this.timeout = undefined;
    this.status = 0;
    this.aborted = 0;
    this.sentBody = undefined;
    this.onload = null;
    this.onerror = null;
    this.onabort = null;
    this.ontimeout = null;
  }

  open(method, url) {
    this.method = method;
    this.url = url;
    this.responseURL = String(url);
  }

  setRequestHeader(name, value) {
    this.headers[name] = value;
  }

  send(body) {
    this.sentBody = body;
  }

  abort() {
    this.aborted += 1;
    this.onabort?.();
  }
}

const uploadFile = new Blob(["payload"], { type: "application/pdf" });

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
  assert.equal(adapter.mock.calls[1].arguments[0].timeout, 10_000);

  const confirmed = await materials.confirmMaterialUpload(ticket.fileId, { uploadId: id(25) });
  assert.equal(confirmed.uploadState, "CONFIRMED");
  const confirmRequest = adapter.mock.calls[2].arguments[0];
  assert.equal(confirmRequest.url, `/material-files/${ticket.fileId}/confirm`);
  assert.equal(confirmRequest.timeout, 180_000);
  assert.deepEqual(JSON.parse(confirmRequest.data), { uploadId: id(25) });
});

test("avatar and attachment confirmation share the extended deadline", async (t) => {
  const adapter = mockTransport(t, () => ({ status: 200, data: {} }));
  const { account, qa } = createApiClient();
  await account.confirmAvatarUpload(id(25));
  await qa.confirmAttachmentUpload(id(24), id(25));
  await account.profile();
  assert.deepEqual(
    adapter.mock.calls.map(({ arguments: [config] }) => config.timeout),
    [180_000, 180_000, 10_000],
  );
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

test("extraction retry accepts both 202 and 200 answers", async (t) => {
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

test("material conflicts surface the published code and status", async (t) => {
  const cases = [
    { status: 409, code: "IMPACT_CHANGED" },
    { status: 409, code: "TAKEDOWN_REQUEST_EXISTS" },
    { status: 409, code: "EXTRACTION_NOT_READY" },
    { status: 409, code: "CANDIDATE_ALREADY_EXISTS" },
    { status: 409, code: "UPLOAD_MISMATCH" },
    { status: 503, code: "DEPENDENCY_UNAVAILABLE" },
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

test("material object upload validates the HTTPS address and keeps response classification", async (t) => {
  t.mock.timers.enable({ apis: ["setTimeout"] });
  let request;
  const options = {
    idleTimeoutMs: 100,
    createRequest: () => (request = new FakeXMLHttpRequest()),
  };

  await assert.rejects(
    putObject({ ...ticket, putUrl: "http://storage.example.test/put" }, uploadFile, options),
    (error) => {
      assert.equal(error.message, "上传地址不可用，请重新申请上传。");
      return true;
    },
  );
  await assert.rejects(
    putObject(
      { ...ticket, putUrl: "https://user:pass@storage.example.test/put" },
      uploadFile,
      options,
    ),
    (error) => {
      assert.equal(error.message, "上传地址不可用，请重新申请上传。");
      return true;
    },
  );
  assert.equal(request, undefined);

  const rejected = uploadAndConfirmMaterial(
    ticket,
    uploadFile,
    async () => {
      assert.fail("A definitive storage rejection must not call confirmation.");
    },
    options,
  );
  assert.equal(request.method, "PUT");
  assert.equal(String(request.url), ticket.putUrl);
  assert.equal(request.withCredentials, false);
  assert.equal(request.timeout, undefined);
  assert.deepEqual(request.headers, ticket.requiredHeaders);
  assert.equal(request.sentBody, uploadFile);
  request.status = 403;
  request.onload?.();
  await assert.rejects(rejected, (error) => {
    assert.equal(error.message, "存储拒绝了本次上传，请重试。");
    return true;
  });

  for (const status of [409, 412, 500]) {
    const pending = putObject(ticket, uploadFile, options);
    request.status = status;
    request.onload?.();
    const result = await pending;
    assert.equal(result.status, status);
    assert.equal(result.timedOut, false);
  }

  const networkFailure = putObject(ticket, uploadFile, options);
  request.onerror?.();
  const result = await networkFailure;
  assert.equal(result.status, undefined);
  assert.equal(result.timedOut, false);

  const redirected = putObject(ticket, uploadFile, options);
  request.status = 403;
  request.responseURL = "https://other.example.test/put";
  request.onload?.();
  assert.deepEqual(await redirected, { status: undefined, timedOut: false });
});

test("upload progress keeps the idle watchdog alive beyond the original total window", async (t) => {
  t.mock.timers.enable({ apis: ["setTimeout"] });
  let request;
  const progress = [];
  let confirmCalls = 0;
  let confirming = false;
  const upload = uploadAndConfirmMaterial(
    ticket,
    uploadFile,
    async () => {
      confirmCalls += 1;
    },
    {
      idleTimeoutMs: 30,
      createRequest: () => (request = new FakeXMLHttpRequest()),
      onProgress: (percent) => progress.push(percent),
      onConfirming: () => {
        confirming = true;
      },
    },
  );

  for (let loaded = 1; loaded <= 6; loaded += 1) {
    t.mock.timers.tick(20);
    assert.equal(request.aborted, 0);
    request.upload.onprogress?.({ loaded, total: 6, lengthComputable: true });
  }
  assert.equal(request.aborted, 0);
  assert.equal(progress.at(-1), 100);

  request.upload.onload?.({ loaded: 6, total: 6, lengthComputable: true });
  t.mock.timers.tick(29);
  assert.equal(request.aborted, 0);
  request.status = 200;
  request.onload?.();
  await upload;
  assert.equal(confirmCalls, 1);
  assert.equal(confirming, true);

  t.mock.timers.tick(1000);
  assert.equal(request.aborted, 0);
});

test("repeated progress with the same loaded value does not reset the idle watchdog", async (t) => {
  t.mock.timers.enable({ apis: ["setTimeout"] });
  let request;
  let confirmCalls = 0;
  const upload = uploadAndConfirmMaterial(
    ticket,
    uploadFile,
    async () => {
      confirmCalls += 1;
    },
    {
      idleTimeoutMs: 50,
      createRequest: () => (request = new FakeXMLHttpRequest()),
    },
  );

  request.upload.onprogress?.({ loaded: 2, total: 8, lengthComputable: true });
  t.mock.timers.tick(30);
  request.upload.onprogress?.({ loaded: 2, total: 8, lengthComputable: true });
  t.mock.timers.tick(19);
  assert.equal(request.aborted, 0);
  t.mock.timers.tick(1);
  assert.equal(request.aborted, 1);
  await upload;
  assert.equal(confirmCalls, 1);

  t.mock.timers.tick(1000);
  assert.equal(request.aborted, 1);
});

test("a stalled upload aborts on the idle timeout and still confirms once", async (t) => {
  t.mock.timers.enable({ apis: ["setTimeout"] });
  let request;
  let confirmCalls = 0;
  let confirming = false;
  const upload = uploadAndConfirmMaterial(
    ticket,
    uploadFile,
    async () => {
      confirmCalls += 1;
    },
    {
      idleTimeoutMs: 25,
      createRequest: () => (request = new FakeXMLHttpRequest()),
      onConfirming: () => {
        confirming = true;
      },
    },
  );

  t.mock.timers.tick(24);
  assert.equal(request.aborted, 0);
  t.mock.timers.tick(1);
  assert.equal(request.aborted, 1);
  await upload;
  assert.equal(confirmCalls, 1);
  assert.equal(confirming, true);

  request.status = 200;
  request.onload?.();
  t.mock.timers.tick(1000);
  assert.equal(request.aborted, 1);
});

test("putObject reports the idle timeout and releases its timer after abort", async (t) => {
  t.mock.timers.enable({ apis: ["setTimeout"] });
  let request;
  const pending = putObject(ticket, uploadFile, {
    createRequest: () => (request = new FakeXMLHttpRequest()),
  });
  t.mock.timers.tick(44_999);
  assert.equal(request.aborted, 0);
  t.mock.timers.tick(1);
  const result = await pending;
  assert.equal(result.status, undefined);
  assert.equal(result.timedOut, true);
  assert.equal(request.aborted, 1);
  t.mock.timers.tick(1000);
  assert.equal(request.aborted, 1);
});

test("keeps a finite response wait after the final upload frame", async (t) => {
  t.mock.timers.enable({ apis: ["setTimeout"] });
  let request;
  let confirmCalls = 0;
  const upload = uploadAndConfirmMaterial(
    ticket,
    uploadFile,
    async () => {
      confirmCalls += 1;
    },
    {
      idleTimeoutMs: 40,
      createRequest: () => (request = new FakeXMLHttpRequest()),
    },
  );

  request.upload.onprogress?.({ loaded: 2, total: 4, lengthComputable: true });
  t.mock.timers.tick(30);
  request.upload.onload?.({ loaded: 4, total: 4, lengthComputable: true });
  t.mock.timers.tick(39);
  assert.equal(request.aborted, 0);
  t.mock.timers.tick(1);
  assert.equal(request.aborted, 1);
  await upload;
  assert.equal(confirmCalls, 1);
});

test("a lost PUT response after the last byte still confirms the original ticket once", async (t) => {
  t.mock.timers.enable({ apis: ["setTimeout"] });
  let request;
  const confirm = t.mock.fn(async () => undefined);
  const upload = uploadAndConfirmMaterial(ticket, uploadFile, confirm, {
    createRequest: () => (request = new FakeXMLHttpRequest()),
  });
  request.upload.onprogress?.({ loaded: uploadFile.size, total: uploadFile.size });
  request.onerror?.();
  await upload;
  assert.equal(confirm.mock.callCount(), 1);
  t.mock.timers.tick(90_000);
  assert.equal(request.aborted, 0);
});

test("confirmation failures stop with clear guidance while server rejections keep their reason", async (t) => {
  t.mock.timers.enable({ apis: ["setTimeout"] });
  let request;
  let confirmCalls = 0;

  const stalled = uploadAndConfirmMaterial(
    ticket,
    uploadFile,
    async () => {
      confirmCalls += 1;
      throw new Error("offline");
    },
    {
      idleTimeoutMs: 20,
      createRequest: () => (request = new FakeXMLHttpRequest()),
    },
  );
  t.mock.timers.tick(20);
  await assert.rejects(stalled, (error) => {
    assert.ok(error instanceof Error);
    assert.equal(error.message, "上传等待超时，已停止推进，请重试。");
    return true;
  });
  assert.equal(confirmCalls, 1);
  assert.equal(request.aborted, 1);

  const confirmLost = uploadAndConfirmMaterial(
    ticket,
    uploadFile,
    async () => {
      throw new Error("offline");
    },
    {
      idleTimeoutMs: 20,
      createRequest: () => (request = new FakeXMLHttpRequest()),
    },
  );
  request.status = 200;
  request.onload?.();
  await assert.rejects(confirmLost, (error) => {
    assert.equal(error.message, "上传未获确认，已停止推进，请重试。");
    return true;
  });

  const rejection = new ApiError("UPLOAD_MISMATCH", "上传凭证与所选文件不匹配，请重新上传。", 409);
  const serverRejected = uploadAndConfirmMaterial(
    ticket,
    uploadFile,
    async () => {
      throw rejection;
    },
    {
      idleTimeoutMs: 20,
      createRequest: () => (request = new FakeXMLHttpRequest()),
    },
  );
  t.mock.timers.tick(20);
  assert.equal(request.aborted, 1);
  await assert.rejects(serverRejected, (error) => {
    assert.equal(error, rejection);
    assert.equal(error.status, 409);
    assert.equal(error.message, "上传凭证与所选文件不匹配，请重新上传。");
    return true;
  });
});

test("TC-A-33 concurrent object uploads keep updates blocked until the last transfer ends", async () => {
  const requests = [new FakeXMLHttpRequest(), new FakeXMLHttpRequest()];
  assert.equal(writesPending(), false);
  const uploads = requests.map((request) =>
    putObject(ticket, uploadFile, { createRequest: () => request }),
  );
  assert.equal(writesPending(), true);
  requests[0].abort();
  await uploads[0];
  assert.equal(writesPending(), true);
  requests[1].status = 200;
  requests[1].onload();
  await uploads[1];
  assert.equal(writesPending(), false);
});
