import assert from "node:assert/strict";
import { test } from "node:test";
import axios from "axios";
import {
  createApiClient,
  defaultGenerationOptionsDraft,
  generationOptionsRequest,
  isGenerationOptionSupported,
  normalizeOptionsForCapabilities,
  qaMethods,
  supportedThinkingLevels,
  thinkingLevelLabel,
} from "../src/index.ts";

const capabilities = {
  queryRewriteEnabledSupported: true,
  queryRewriteEnabledDefault: false,
  supportedThinkingLevels: ["OFF", "MEDIUM"],
  defaultThinkingLevel: "MEDIUM",
  optionsVersion: "qa-generation-options-v2",
};
const view = {
  requested: { queryRewriteEnabled: true, thinkingLevel: "OFF" },
  effective: { queryRewriteEnabled: true, thinkingLevel: "OFF" },
  version: "qa-generation-options-v2",
};

test("defaults explicitly request medium with rewrite disabled", () => {
  const draft = defaultGenerationOptionsDraft();
  assert.deepEqual(draft, { queryRewriteEnabled: false, thinkingLevel: "MEDIUM" });
  assert.deepEqual(generationOptionsRequest(draft), {
    queryRewriteEnabled: false,
    thinkingLevel: "MEDIUM",
  });
  assert.deepEqual(generationOptionsRequest(undefined), { queryRewriteEnabled: false });
  assert.deepEqual(generationOptionsRequest({ queryRewriteEnabled: true, thinkingLevel: "OFF" }), {
    queryRewriteEnabled: true,
    thinkingLevel: "OFF",
  });
});

test("only capability-declared thinking levels are offered", () => {
  assert.deepEqual(supportedThinkingLevels(capabilities), ["OFF", "MEDIUM"]);
  assert.deepEqual(supportedThinkingLevels({ ...capabilities, supportedThinkingLevels: [] }), []);
  assert.deepEqual(
    supportedThinkingLevels({ ...capabilities, supportedThinkingLevels: ["HIGH", "OFF"] }),
    ["OFF", "HIGH"],
  );
  assert.deepEqual(supportedThinkingLevels(null), []);
});

test("unsupported levels fall back to a verified default independently of rewrite", () => {
  assert.equal(
    normalizeOptionsForCapabilities(
      { queryRewriteEnabled: true, thinkingLevel: "LOW" },
      capabilities,
    ).thinkingLevel,
    "MEDIUM",
  );
  assert.equal(
    normalizeOptionsForCapabilities(
      { queryRewriteEnabled: true, thinkingLevel: "LOW" },
      capabilities,
    ).queryRewriteEnabled,
    true,
  );
  assert.equal(
    normalizeOptionsForCapabilities(
      { queryRewriteEnabled: true, thinkingLevel: "OFF" },
      capabilities,
    ).thinkingLevel,
    "OFF",
  );
  assert.equal(
    normalizeOptionsForCapabilities({ queryRewriteEnabled: true, thinkingLevel: "OFF" }, null)
      .queryRewriteEnabled,
    false,
  );
  assert.equal(
    isGenerationOptionSupported({ queryRewriteEnabled: true, thinkingLevel: null }, capabilities),
    true,
  );
  assert.equal(
    isGenerationOptionSupported({ queryRewriteEnabled: true, thinkingLevel: "HIGH" }, capabilities),
    false,
  );
  assert.equal(
    isGenerationOptionSupported({ queryRewriteEnabled: true, thinkingLevel: null }, null),
    false,
  );
});

test("unverified thinking capability omits the request level", () => {
  const draft = defaultGenerationOptionsDraft();
  for (const options of [null, { ...capabilities, supportedThinkingLevels: [] }]) {
    assert.equal(normalizeOptionsForCapabilities(draft, options).thinkingLevel, null);
    assert.deepEqual(generationOptionsRequest(normalizeOptionsForCapabilities(draft, options)), {
      queryRewriteEnabled: false,
    });
    assert.equal(
      isGenerationOptionSupported({ queryRewriteEnabled: false, thinkingLevel: null }, options),
      false,
    );
  }
});

test("thinking labels distinguish provider default from explicit levels", () => {
  assert.equal(thinkingLevelLabel("PROVIDER_DEFAULT"), "供应商默认");
  assert.equal(thinkingLevelLabel("OFF"), "关闭思考");
});

test("QA-02 and QA-05 client methods use owned paths and preserve option payloads", async (t) => {
  const requests = [];
  const adapter = t.mock.fn(async (config) => {
    requests.push(config);
    return { data: view, status: 200, headers: {}, config };
  });
  t.mock.method(
    axios,
    "create",
    (config) => new axios.Axios({ ...axios.defaults, ...config, adapter }),
  );
  const client = createApiClient();
  const body = {
    requestId: "40000000-0000-4000-8000-000000000001",
    operation: "ASK",
    text: "问题",
    base: { tailAnswerVersionId: null, historyRevision: "0" },
    options: { queryRewriteEnabled: true, thinkingLevel: "OFF" },
  };
  await client.qa.acceptGeneration("10000000-0000-4000-8000-000000000001", body);
  await client.qa.getSession(
    "10000000-0000-4000-8000-000000000001",
    "30000000-0000-4000-8000-000000000001",
  );
  assert.equal(requests[0].method, "post");
  assert.equal(requests[0].url, "/qa/sessions/10000000-0000-4000-8000-000000000001/generations");
  assert.deepEqual(JSON.parse(requests[0].data), body);
  assert.equal(requests[0].baseURL, "/api/v1");
  assert.equal(requests[0].withXSRFToken, true);
  assert.equal(requests[1].method, "get");
  assert.equal(requests[1].url, "/qa/sessions/10000000-0000-4000-8000-000000000001");
  assert.equal(requests[1].params.answerVersionId, "30000000-0000-4000-8000-000000000001");
  assert.throws(() => qaMethods(client.request).getSession("//evil"), TypeError);
});

test("QA-10 and QA-11 client methods use owned session paths and CSRF writes", async (t) => {
  const requests = [];
  const adapter = t.mock.fn(async (config) => {
    requests.push(config);
    return { data: {}, status: 200, headers: {}, config };
  });
  t.mock.method(
    axios,
    "create",
    (config) => new axios.Axios({ ...axios.defaults, ...config, adapter }),
  );
  const client = createApiClient();
  const sessionId = "10000000-0000-4000-8000-000000000001";
  const uploadId = "20000000-0000-4000-8000-000000000001";
  const body = {
    requestId: "40000000-0000-4000-8000-000000000001",
    filename: "notes.pdf",
    fileSpec: {
      mediaType: "application/pdf",
      sizeBytes: 12,
      checksumAlgorithm: "SHA-256",
      checksum: "a".repeat(64),
    },
  };
  await client.qa.beginAttachmentUpload(sessionId, body);
  await client.qa.confirmAttachmentUpload(sessionId, uploadId);
  assert.equal(requests[0].method, "post");
  assert.equal(requests[0].url, `/qa/sessions/${sessionId}/attachments/uploads`);
  assert.deepEqual(JSON.parse(requests[0].data), body);
  assert.equal(requests[0].withXSRFToken, true);
  assert.equal(requests[1].method, "post");
  assert.equal(
    requests[1].url,
    `/qa/sessions/${sessionId}/attachments/uploads/${uploadId}/confirm`,
  );
  assert.equal(requests[1].withXSRFToken, true);
});
