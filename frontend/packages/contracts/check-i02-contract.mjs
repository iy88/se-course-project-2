import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { businessFixture } from "./test/i02-business-fixture.mjs";
import { fixedBoundaries } from "./test/i02-static-boundaries.mjs";
import { fixtureApi } from "./test/i02-fixture-api.mjs";

const read = (path) => JSON.parse(readFileSync(new URL(path, import.meta.url), "utf8"));
const spec = read("../../../backend/backend-app/src/main/resources/static/openapi.json");
const { named, boundaries } = read(
  "../../../backend/backend-app/src/test/resources/contracts/i02-fixtures.json",
);

function matches(shape, value) {
  if (shape.$ref) {
    const name = shape.$ref.split("/").at(-1);
    return matches(spec.components.schemas[name], value);
  }
  if (shape.oneOf)
    return shape.oneOf.filter((alternative) => matches(alternative, value)).length === 1;
  if (shape.allOf) return shape.allOf.every((alternative) => matches(alternative, value));
  if (shape.anyOf) return shape.anyOf.some((alternative) => matches(alternative, value));
  if ("const" in shape && !Object.is(shape.const, value)) return false;
  if (shape.enum && !shape.enum.includes(value)) return false;
  switch (shape.type) {
    case "object":
      return (
        value !== null &&
        typeof value === "object" &&
        !Array.isArray(value) &&
        (shape.required ?? []).every((key) => Object.hasOwn(value, key)) &&
        Object.entries(value).every(([key, item]) =>
          Object.hasOwn(shape.properties ?? {}, key)
            ? matches(shape.properties[key], item)
            : shape.additionalProperties !== false,
        )
      );
    case "array":
      return Array.isArray(value) && value.every((item) => matches(shape.items, item));
    case "integer":
      return (
        Number.isSafeInteger(value) &&
        value >= (shape.minimum ?? Number.MIN_SAFE_INTEGER) &&
        value <= (shape.maximum ?? Number.MAX_SAFE_INTEGER)
      );
    case "number":
      return (
        typeof value === "number" &&
        Number.isFinite(value) &&
        value >= (shape.minimum ?? -Infinity) &&
        value <= (shape.maximum ?? Infinity)
      );
    case "string":
      return (
        typeof value === "string" &&
        (shape.format !== "uuid" || /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/iu.test(value))
      );
    case "boolean":
      return typeof value === "boolean";
    case "null":
      return value === null;
    default:
      throw new Error(`Unsupported fixture schema type: ${shape.type}`);
  }
}

function resolveSchema(shape) {
  if (!shape?.$ref) return shape;
  const name = shape.$ref.split("/").at(-1);
  return resolveSchema(spec.components.schemas[name]);
}

function responseShapes(shape) {
  const resolved = resolveSchema(shape);
  if (resolved.oneOf) return resolved.oneOf.flatMap(responseShapes);
  if (resolved.allOf) return resolved.allOf.flatMap(responseShapes);
  return [resolved];
}

function requiredFields(shape) {
  return resolveSchema(shape).required ?? [];
}

function hasProperty(shape, name) {
  return Object.hasOwn(resolveSchema(shape).properties ?? {}, name);
}

function operationParameter(operation, name) {
  for (const parameter of operation.parameters ?? []) {
    const resolved = parameter.$ref
      ? spec.components.parameters[parameter.$ref.split("/").at(-1)]
      : parameter;
    if (resolved.name === name) return resolved;
  }
  return undefined;
}

for (const [name, schema] of [
  ["section", "CourseSectionResponse"],
  ["tooLarge", "CourseSectionResponse"],
  ["learningVisit", "LearningVisitRequest"],
  ["recentCourses", "RecentCourses"],
  ["recentBrowsing", "RecentBrowsingPage"],
  ["courseWithZero", "CourseDiscoveryItem"],
  ["courseUnknown", "CourseDiscoveryItem"],
  ["feedback", "SubmitFeedbackRequest"],
  ["embedding", "ModelCallAttempt"],
  ["adminLearningStatistics", "AdminLearningStatistics"],
  ["adminObjectStatistics", "AdminObjectStatistics"],
  ["adminFeedbackStatistics", "AdminFeedbackStatistics"],
  ["adminModelDailyUsage", "AdminModelDailyUsage"],
]) {
  assert.ok(
    matches(spec.components.schemas[schema], named[name]),
    `${name} does not match ${schema}`,
  );
}

assert.equal(spec.paths["/me/learning-records"], undefined);
assert.equal(spec.components.schemas.PersonalLearningRecords, undefined);
const recentCourses = spec.paths["/me/recent-courses"].get;
assert.deepEqual(recentCourses.security, [{ session: [] }]);
assert.equal(
  recentCourses.responses[200].content["application/json"].schema.$ref,
  "#/components/schemas/RecentCourses",
);
const recentBrowsing = spec.paths["/me/recent-browsing"].get;
assert.deepEqual(recentBrowsing.security, [{ session: [] }]);
assert.equal(
  recentBrowsing.responses[200].content["application/json"].schema.$ref,
  "#/components/schemas/RecentBrowsingPage",
);
assert.equal(operationParameter(recentBrowsing, "cursor").schema.maxLength, 512);
assert.equal(operationParameter(recentBrowsing, "limit").name, "limit");
assert.deepEqual(spec.components.schemas.BrowsePeriod.enum, ["TODAY", "YESTERDAY", "LAST_WEEK"]);
assert.ok(
  !matches(spec.components.schemas.RecentBrowsingPage, {
    ...named.recentBrowsing,
    items: [{ ...named.recentBrowsing.items[0], period: "OLDER" }],
  }),
);
assert.ok(spec.components.schemas.RecentCourses.properties.items.maxItems === 4);

for (const [name, fields] of [
  ["adminLearningStatistics", ["courseVisits", "sectionVisits", "materialVisits"]],
  ["adminObjectStatistics", ["visits"]],
  ["adminFeedbackStatistics", ["submitted", "replied"]],
]) {
  const bucketed = named[name];
  assert.equal(Date.parse(bucketed.daily[0].bucketFrom), Date.parse(bucketed.from));
  assert.equal(Date.parse(bucketed.daily.at(-1).bucketTo), Date.parse(bucketed.to));
  for (const [i, bucket] of bucketed.daily.entries()) {
    assert.ok(Date.parse(bucket.bucketFrom) < Date.parse(bucket.bucketTo));
    if (i > 0) {
      assert.equal(Date.parse(bucket.bucketFrom), Date.parse(bucketed.daily[i - 1].bucketTo));
    }
    assert.ok(fields.every((key) => Number.isSafeInteger(bucket[key]) && bucket[key] >= 0));
  }
}
assert.ok(
  named.adminLearningStatistics.daily.reduce((sum, day) => sum + day.activeStudents, 0) >
    named.adminLearningStatistics.activeStudents,
);
assert.equal(named.adminModelDailyUsage.unknownUsage, 1);
const usageCases = named.modelUsageBoundaries;
for (const sample of Object.values(usageCases))
  assert.ok(matches(spec.components.schemas.AdminModelDailyUsage, sample));
assert.equal(usageCases.partial.unknownUsage, 1);
assert.equal(usageCases.partial.tokensOut, 0);
assert.equal(usageCases.embedding.tokensOut, 0);
assert.equal(usageCases.embedding.unknownUsage, 0);
assert.equal(usageCases.inFlight.unknownUsage, 0);
assert.equal(usageCases.inFlight.prepared, 1);
for (const path of ["/admin/llm-calls/summary", "/admin/llm-calls"]) {
  const operation = spec.paths[path].get;
  assert.equal(operationParameter(operation, "provider")?.schema.type, "string");
  assert.equal(operationParameter(operation, "model")?.schema.type, "string");
}
for (const field of ["tokensIn", "tokensOut", "totalTokens", "cacheHitInputTokens"]) {
  const shape = spec.components.schemas.AdminModelDailyUsage.properties[field];
  assert.deepEqual(
    shape.anyOf.map((option) => option.type),
    ["integer", "null"],
  );
  assert.equal(named.adminModelDailyUsage[field], null);
  assert.equal(usageCases.empty[field], 0);
  assert.equal(usageCases.inFlight[field], null);
  assert.ok(matches(shape, null));
  assert.ok(matches(shape, 0));
  assert.ok(!matches(shape, -1));
  assert.ok(!matches(shape, "0"));
}
for (const path of [
  "/admin/statistics",
  "/admin/statistics/objects",
  "/admin/statistics/feedback",
]) {
  assert.deepEqual(spec.paths[path].get.security, [{ session: [] }]);
}

const extraction = spec.paths["/materials/{materialId}/extraction"].get;
assert.equal(operationParameter(extraction, "versionId").required, true);
assert.equal(operationParameter(extraction, "page"), undefined);
assert.equal(operationParameter(extraction, "size"), undefined);
assert.equal(spec.paths["/admin/statistics/objects"].get.responses["404"], undefined);
for (const path of [
  "/learning/visits",
  "/feedbacks",
  "/feedbacks/{feedbackId}/conclusions",
  "/feedbacks/{feedbackId}/disputes",
]) {
  assert.equal(spec.paths[path].post.responses["403"].$ref, "#/components/responses/Forbidden");
}

const reviewFilter = operationParameter(spec.paths["/admin/course-review-requests"].get, "type");
assert.equal(reviewFilter.in, "query");
const submissionTypes = spec.components.schemas.CourseReviewSubmission.properties.type.enum;
assert.ok(submissionTypes.includes("PRACTICE_UPDATE"));
for (const type of [...submissionTypes, "OFFLINE"]) {
  assert.ok(matches(reviewFilter.schema, type), `Cannot filter course reviews by ${type}`);
}

const removeMistake = spec.paths["/me/mistakes/{mistakeId}"].delete;
assert.ok(removeMistake.responses[200]);
for (const status of [404, 409, 422]) {
  assert.equal(removeMistake.responses[status], undefined);
}

const publicCourseTags = spec.paths["/public/course-tags"].get;
assert.deepEqual(publicCourseTags.security, []);
assert.deepEqual(
  publicCourseTags.parameters.map((parameter) => parameter.name ?? parameter.$ref),
  ["categoryId", "cursor", "#/components/parameters/PageItemLimit"],
);
assert.deepEqual(Object.keys(publicCourseTags.responses), ["200", "400", "503"]);
const publicTagPage = spec.components.schemas.PublicCourseTagPage;
assert.ok(matches(publicTagPage, { items: [] }));
const { proposedName, approvedPendingIndex, publicationFailed, publicationCommitted } =
  named.publicTagRename;
for (const page of [approvedPendingIndex, publicationFailed, publicationCommitted]) {
  assert.ok(matches(publicTagPage, page));
  assert.equal(page.items.length, 1);
}
assert.notEqual(approvedPendingIndex.items[0].name, proposedName);
assert.deepEqual(publicationFailed, approvedPendingIndex);
assert.deepEqual(publicationCommitted.items[0], {
  ...approvedPendingIndex.items[0],
  name: proposedName,
});
assert.ok(!matches(publicTagPage, { items: [{ tagId: "invalid", name: "Invalid" }] }));
assert.ok(
  !matches(publicTagPage, {
    items: [
      {
        tagId: "00000000-0000-4000-8000-000000000021",
        name: "机器学习",
        status: "PROPOSED",
      },
    ],
  }),
);

assert.equal(
  matches(spec.components.schemas.CourseSectionResponse, {
    ...named.tooLarge,
    bodyMarkdown: "Truncated",
  }),
  false,
);
assert.equal(
  matches(spec.components.schemas.PublicCourse, {
    ...named.courseUnknown,
    match: { kind: "MATERIAL", excerpt: "Hidden" },
  }),
  false,
);
assert.equal(
  matches(spec.components.schemas.LearningVisitRequest, {
    ...named.learningVisit,
    actorId: named.learningVisit.visitId,
  }),
  false,
);
assert.equal(
  named.section.prefetchBytes,
  Buffer.byteLength(
    JSON.stringify({
      bodyMarkdown: named.section.bodyMarkdown,
      references: named.section.references,
    }),
  ),
);
assert.equal(named.tooLarge.requiredBytes, named.section.prefetchBytes);
const section = spec.paths[boundaries.sectionRead.path].get;
assert.ok(section.parameters.some(({ name }) => name === "validateOnly"));
assert.ok(section.responses[boundaries.sectionRead.ok].content);
assert.equal(section.responses[boundaries.sectionRead.revalidate].content, undefined);
assert.ok(section.responses[boundaries.sectionRead.stale]);
for (const { path, redirect } of [boundaries.referenceOpen, boundaries.materialOpen]) {
  const operation = spec.paths[path].get;
  assert.deepEqual(operation.security, [{ session: [] }]);
  assert.equal(operation.responses[redirect].content, undefined);
  assert.equal(operation.responses[redirect].headers.Location.required, true);
  assert.equal(
    operation.responses[redirect].headers["Cache-Control"].schema.const,
    "private, no-store",
  );
}
const referenceVersion = operationParameter(
  spec.paths[boundaries.referenceOpen.path].get,
  "versionId",
);
assert.ok(referenceVersion, "reference open must accept an optional displayed material version");
assert.equal(referenceVersion.in, "query");
assert.equal(referenceVersion.required, undefined);
assert.equal(referenceVersion.schema.format, "uuid");
assert.deepEqual(spec.paths["/public/courses"].get.security, []);
assert.equal(spec.components.parameters.PageSize.schema.maximum, undefined);
assert.equal(spec.components.parameters.PageItemLimit.schema.maximum, undefined);

const pageFields = ["items", "page", "size", "total", "hasNext"];
const pageSample = {
  items: [],
  page: 1,
  size: 12,
  total: 0,
  hasNext: false,
  indexVersion: "gtest:2",
};

for (const path of ["/public/courses", "/courses"]) {
  const operation = spec.paths[path].get;
  for (const name of ["page", "size"]) {
    assert.ok(operationParameter(operation, name), `${path} is missing ${name}`);
  }
  assert.equal(
    operationParameter(operation, "searchId"),
    undefined,
    `${path} must not accept a search id`,
  );
  const indexVersionHeader = operationParameter(operation, "X-Course-Index-Version");
  assert.ok(indexVersionHeader, `${path} must accept the index version header`);
  assert.equal(indexVersionHeader.in, "header");
  assert.equal(indexVersionHeader.required, undefined);
  assert.equal(indexVersionHeader.schema.type, "string");
  assert.equal(
    operation.responses["410"],
    undefined,
    `${path} must not expose a snapshot expiry response`,
  );
  assert.ok(operation.responses["500"], `${path} needs an unavailable dependency response`);
}

const publicCourseSearch = spec.paths["/public/courses"].get;
assert.ok(operationParameter(publicCourseSearch, "cursor"));
assert.ok(operationParameter(publicCourseSearch, "limit"));
const publicPageShapes = responseShapes(
  publicCourseSearch.responses["200"].content["application/json"].schema,
);
assert.equal(publicPageShapes.length, 2, "public search must publish both response shapes");
const publicKeywordPage = publicPageShapes.find((shape) =>
  pageFields.every((name) => requiredFields(shape).includes(name)),
);
assert.ok(publicKeywordPage, "public keyword search must publish a numeric page");
assert.ok(
  pageFields.every((name) => hasProperty(publicKeywordPage, name)),
  "public keyword search must publish page, size, total and hasNext",
);
assert.equal(hasProperty(publicKeywordPage, "searchId"), false);
assert.ok(
  requiredFields(publicKeywordPage).includes("indexVersion"),
  "public keyword paging must publish the index version",
);
assert.equal(
  resolveSchema(publicKeywordPage.properties.total).maximum,
  100,
  "public keyword total must cap the pageable ranking at 100",
);
assert.ok(matches(publicKeywordPage, pageSample));
assert.ok(!matches(publicKeywordPage, { ...pageSample, total: 101 }));
const publicDirectoryPage = publicPageShapes.find((shape) => shape !== publicKeywordPage);
assert.ok(publicDirectoryPage, "public directory search must keep the cursor page");
assert.ok(hasProperty(publicDirectoryPage, "nextCursor"));
assert.ok(matches(publicDirectoryPage, { items: [], nextCursor: "12" }));
assert.ok(matches(publicDirectoryPage, { items: [] }));

const sessionCourseSearch = spec.paths["/courses"].get;
const sessionPageShapes = responseShapes(
  sessionCourseSearch.responses["200"].content["application/json"].schema,
);
assert.equal(sessionPageShapes.length, 1, "session search must publish one page envelope");
const sessionPage = sessionPageShapes[0];
assert.ok(
  pageFields.every((name) => requiredFields(sessionPage).includes(name)),
  "signed-in search must require page, size, total and hasNext",
);
assert.ok(pageFields.every((name) => hasProperty(sessionPage, name)));
assert.equal(hasProperty(sessionPage, "searchId"), false);
assert.equal(requiredFields(sessionPage).includes("indexVersion"), false);
assert.ok(hasProperty(sessionPage, "indexVersion"));
assert.equal(
  resolveSchema(sessionPage.properties.total).maximum,
  undefined,
  "the signed-in envelope total must not cap blank-keyword directories at 100",
);
assert.match(
  resolveSchema(sessionPage.properties.total).description,
  /at most 100/u,
  "signed-in keyword total must document the 100 course ranking limit",
);
assert.ok(matches(sessionPage, pageSample));
for (const shape of [publicKeywordPage, sessionPage]) {
  assert.ok(hasProperty(shape, "pageResetReason"));
  assert.equal(requiredFields(shape).includes("pageResetReason"), false);
  for (const reason of ["MISSING_INDEX_VERSION", "INDEX_VERSION_CHANGED"]) {
    assert.ok(matches(shape, { ...pageSample, pageResetReason: reason }));
  }
  assert.ok(!matches(shape, { ...pageSample, pageResetReason: "CACHE_MISS" }));
}
assert.equal(hasProperty(publicDirectoryPage, "pageResetReason"), false);
const { indexVersion: _keywordVersion, ...directorySample } = pageSample;
assert.ok(matches(sessionPage, directorySample), "signed-in directory pages omit the version");
assert.equal(
  matches(publicKeywordPage, directorySample),
  false,
  "public keyword pages require the version",
);

const run = fixtureApi({ named });
const key = named.section;
const courseUrl = `/api/v1/courses/${key.courseId}/sections/${key.sectionId}`;
assert.equal(run({ url: courseUrl, authenticated: false }).status, 401);
assert.equal(run({ url: courseUrl, courseIsOnline: false }).status, 404);
assert.equal(
  run({ url: `${courseUrl}?validateOnly=true&contentId=00000000-0000-4000-8000-000000000099` })
    .status,
  409,
);
assert.equal(run({ url: `${courseUrl}?validateOnly=true&contentId=${key.contentId}` }).status, 204);
assert.equal(
  run({ url: `${courseUrl}?validateOnly=true&contentId=${key.contentId}&maxBytes=1` }).status,
  400,
);
assert.deepEqual(
  run({ url: `${courseUrl}?maxBytes=${key.prefetchBytes - 1}` }).body,
  named.tooLarge,
);
assert.deepEqual(run({ url: `${courseUrl}?maxBytes=${key.prefetchBytes}` }).body, key);
const open = run({
  url: `${courseUrl}/references/${key.references[0].referenceId}/open?contentId=${key.contentId}`,
});
assert.equal(open.status, 302);
assert.equal(open.body, undefined);
const visit = { method: "POST", url: "/api/v1/learning/visits", body: named.learningVisit };
assert.equal(run(visit).status, 204);
assert.equal(run(visit).status, 204);
assert.equal(run({ ...visit, body: { ...visit.body, sectionId: undefined } }).status, 409);

const materialRun = fixtureApi({ named });
const [firstTarget, otherTarget, directTarget] = named.materialOpen.targets;
const visitId = named.learningVisit.visitId;
const materialHref = (target) => `${target.path}?contentId=${target.contentId}&visitId=${visitId}`;
const firstUrl = materialHref(firstTarget);
const redirected = materialRun({ url: firstUrl });
assert.equal(redirected.status, 302);
assert.equal(redirected.body, undefined);
assert.ok(redirected.headers.Location);
const fact = materialRun.committedMaterialFacts()[0];
assert.equal(fact.visitId, visitId);
assert.equal(fact.actorId, named.materialOpen.actorId);
assert.equal(fact.materialVersionId, firstTarget.materialVersionId);
assert.equal(fact.sectionId, firstTarget.sectionId);
assert.equal(fact.source, "REFERENCE");
assert.equal(materialRun({ url: firstUrl }).status, 302);
assert.equal(materialRun({ url: materialHref(otherTarget) }).status, 409);
assert.equal(materialRun({ url: firstUrl, authenticated: false }).status, 401);
assert.equal(materialRun({ url: firstUrl, materialIsAvailable: false }).status, 404);
assert.equal(materialRun({ url: firstUrl, courseIsOnline: false }).status, 404);
assert.deepEqual(materialRun.committedMaterialFacts(), [fact]);
assert.equal(materialRun({ url: directTarget.path }).status, 302);
assert.equal(materialRun({ url: directTarget.path }).status, 302);
const directFacts = materialRun.committedMaterialFacts().slice(1);
assert.equal(directFacts.length, 2);
assert.notEqual(directFacts[0].visitId, directFacts[1].visitId);
assert.equal(directFacts[0].source, "DIRECT_LINK");
assert.equal(directFacts[0].courseId, undefined);

const business = businessFixture(named);
const w = named.writes;
const draftPath = `/api/v1/courses/${named.section.courseId}/draft`;
const confirmPath = `/api/v1/material-files/${w.confirmed.fileId}/confirm`;
const restrictionPath = `/api/v1/materials/${w.materialCount.objectId}/restriction`;
const cases = [
  ["POST", "/courses", "/api/v1/courses", w.create, 201],
  ["PUT", "/courses/{courseId}/draft", draftPath, w.draft, 200],
  ["PUT", "/courses/{courseId}/draft/structure", `${draftPath}/structure`, w.structure, 200],
  ["PUT", "/courses/{courseId}/draft/bindings", `${draftPath}/bindings`, w.bindings, 200],
  ["POST", "/material-files/{fileId}/confirm", confirmPath, w.confirm, 200],
  ["PUT", "/materials/{materialId}/restriction", restrictionPath, w.restrict, 200],
  [
    "GET",
    "/sections/{sectionId}/visit-count",
    `/api/v1/sections/${w.sectionCount.objectId}/visit-count`,
    undefined,
    200,
  ],
  [
    "GET",
    "/materials/{materialId}/visit-count",
    `/api/v1/materials/${w.materialCount.objectId}/visit-count`,
    undefined,
    200,
  ],
];
for (const [method, path, pathname, body, status] of cases) {
  const contract = spec.paths[path][method.toLowerCase()];
  assert.equal(contract["x-iteration"], "I02");
  assert.equal(business({ method, pathname, authenticated: false, body }).status, 401);
  if (method !== "GET") {
    assert.equal(business({ method, pathname, canMaintain: false, body }).status, 403);
    assert.ok(matches(contract.requestBody.content["application/json"].schema, body));
  }
  const actual = business({ method, pathname, body });
  assert.equal(actual.status, status);
  assert.ok(matches(contract.responses[status].content["application/json"].schema, actual.body));
}
assert.equal(business({ method: "PUT", pathname: draftPath, body: w.draft }).status, 409);
assert.deepEqual(
  business({ method: "POST", pathname: confirmPath, body: w.confirm }).body,
  w.confirmed,
);

const extraFixtures = fixedBoundaries(named.additionalBoundaries);
for (const sample of named.additionalBoundaries) {
  const operation = spec.paths[sample.path][sample.method.toLowerCase()];
  assert.equal(operation["x-iteration"], "I02");
  assert.equal(
    extraFixtures({ ...sample, authenticated: false }).status,
    sample.public ? sample.status : 401,
  );
  const actual = extraFixtures(sample);
  assert.equal(actual.status, sample.status);
  const response = operation.responses[sample.status];
  if (sample.status === 302) {
    assert.equal(response.content, undefined);
    assert.equal(response.headers.Location.required, true);
    assert.equal(actual.headers["Cache-Control"], response.headers["Cache-Control"].schema.const);
    assert.ok(actual.headers.Location);
    assert.equal(actual.body, undefined);
  } else {
    const wire = response.content["application/json"].schema;
    assert.ok(matches(wire, actual.body), operation.operationId);
  }
  if (sample.request !== undefined) {
    assert.ok(
      matches(operation.requestBody.content["application/json"].schema, sample.request),
      operation.operationId,
    );
  }
}

const covered = new Set([
  ...cases.map(([method, path]) => `${method} ${path}`),
  ...named.additionalBoundaries.map(({ method, path }) => `${method} ${path}`),
  "GET /courses/{courseId}/sections/{sectionId}/references/{referenceId}/open",
  "GET /materials/{materialId}/open",
  "POST /learning/visits",
]);
for (const [path, methods] of Object.entries(spec.paths)) {
  for (const [method, operation] of Object.entries(methods)) {
    if (operation["x-iteration"] === "I02") {
      assert.equal(operation["x-implementation-status"], "implemented", operation.operationId);
      assert.ok(covered.has(`${method.toUpperCase()} ${path}`), operation.operationId);
    }
  }
}

// The draft binding list has no product cap; directory-query pagination is a separate contract.
const taxonomy = spec.components.schemas.CourseDraftTaxonomyUpdate;
assert.equal(taxonomy.properties.tags.maxItems, undefined);
assert.ok(
  matches(taxonomy, {
    draftRevision: 1,
    category: null,
    tags: Array.from({ length: 9 }, (_, index) => ({
      directoryId: `00000000-0000-4000-8000-${String(index + 1).padStart(12, "0")}`,
    })),
    newCategory: null,
    newTags: [],
    renameCategory: null,
    renameTags: [],
  }),
);
