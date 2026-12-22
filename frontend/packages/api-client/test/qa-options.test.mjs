import assert from "node:assert/strict";
import { test } from "node:test";
import axios from "axios";
import {
  QA_GENERATION_CAPABILITIES_FALLBACK,
  createApiClient,
  defaultGenerationOptionsDraft,
  generationOptionsRequest,
  isGenerationOptionSupported,
  isUnsupportedOptionError,
  normalizeOptionsForCapabilities,
  qaMethods,
  summarizeGenerationOptions,
  supportedThinkingLevels,
  thinkingLevelLabel,
} from "../src/index.ts";

const capabilities = {
  queryRewriteEnabledSupported: true,
  queryRewriteEnabledDefault: false,
  supportedThinkingLevels: ["OFF"],
  defaultThinkingLevel: "PROVIDER_DEFAULT",
  optionsVersion: "qa-generation-options-v1",
};
const view = {
  requested: { queryRewriteEnabled: true, thinkingLevel: "OFF" },
  effective: { queryRewriteEnabled: true, thinkingLevel: "OFF" },
  version: "qa-generation-options-v1",
};

test("defaults keep rewrite disabled and preserve provider default thinking", () => {
  const draft = defaultGenerationOptionsDraft();
  assert.deepEqual(draft, { queryRewriteEnabled: false, thinkingLevel: null });
  assert.deepEqual(generationOptionsRequest(draft), { queryRewriteEnabled: false });
  assert.deepEqual(generationOptionsRequest(undefined), { queryRewriteEnabled: false });
  assert.deepEqual(generationOptionsRequest({ queryRewriteEnabled: true, thinkingLevel: "OFF" }), {
    queryRewriteEnabled: true,
    thinkingLevel: "OFF",
  });
});

test("only capability-declared thinking levels are offered", () => {
  assert.deepEqual(supportedThinkingLevels(capabilities), ["OFF"]);
  assert.deepEqual(supportedThinkingLevels({ ...capabilities, supportedThinkingLevels: [] }), []);
  assert.deepEqual(
    supportedThinkingLevels({ ...capabilities, supportedThinkingLevels: ["HIGH", "OFF"] }),
    ["OFF", "HIGH"],
  );
  assert.deepEqual(supportedThinkingLevels(null), []);
  assert.deepEqual(supportedThinkingLevels(QA_GENERATION_CAPABILITIES_FALLBACK), []);
});

test("unsupported levels are hidden and normalized without touching rewrite independently", () => {
  assert.equal(
    normalizeOptionsForCapabilities(
      { queryRewriteEnabled: true, thinkingLevel: "LOW" },
      capabilities,
    ).thinkingLevel,
    null,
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
    isGenerationOptionSupported(
      { queryRewriteEnabled: true, thinkingLevel: "MEDIUM" },
      capabilities,
    ),
    false,
  );
  assert.equal(
    isGenerationOptionSupported(
      { queryRewriteEnabled: true, thinkingLevel: null },
      QA_GENERATION_CAPABILITIES_FALLBACK,
    ),
    false,
  );
});

test("history summary shows requested and effective options or an explicit legacy state", () => {
  const summary = summarizeGenerationOptions(view);
  assert.equal(summary.legacy, false);
  assert.equal(summary.queryRewriteLabel, "开启");
  assert.equal(summary.requestedThinkingLabel, "关闭思考");
  assert.equal(summary.effectiveThinkingLabel, "关闭思考");
  assert.equal(summary.version, "qa-generation-options-v1");
  assert.equal(summary.differsFromRequested, false);

  const defaultSummary = summarizeGenerationOptions({
    requested: { queryRewriteEnabled: false, thinkingLevel: null },
    effective: { queryRewriteEnabled: false, thinkingLevel: "PROVIDER_DEFAULT" },
    version: "qa-generation-options-v1",
  });
  assert.equal(defaultSummary.queryRewriteLabel, "关闭");
  assert.equal(defaultSummary.requestedThinkingLabel, "供应商默认");
  assert.equal(defaultSummary.effectiveThinkingLabel, "供应商默认");
  assert.equal(defaultSummary.differsFromRequested, false);

  const legacy = summarizeGenerationOptions(undefined);
  assert.equal(legacy.legacy, true);
  assert.equal(legacy.effectiveThinkingLabel, "未记录");
  assert.equal(thinkingLevelLabel("PROVIDER_DEFAULT"), "供应商默认");
  assert.equal(thinkingLevelLabel("OFF"), "关闭思考");
  assert.equal(isUnsupportedOptionError({ code: "QA_MODEL_OPTION_UNSUPPORTED" }), true);
  assert.equal(isUnsupportedOptionError({ code: "OTHER" }), false);
  assert.equal(isUnsupportedOptionError(null), false);
});

test("QA-02 and QA-05 client methods use owned paths and preserve option payloads", async (t) => {
  const requests = [];
  const adapter = t.mock.fn(async (config) => {
    requests.push(config);
    return {
      data: config.method === "POST" ? view : view,
      status: 200,
      headers: {},
      config,
    };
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
