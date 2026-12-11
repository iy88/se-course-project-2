import { materialOpenFixture } from "./i02-material-open-fixture.mjs";

function error(status, code) {
  return { status, body: { code, message: code } };
}

function response(status, body, headers = {}) {
  return {
    status,
    headers: { "Cache-Control": "private, no-store", ...headers },
    ...(body === undefined ? {} : { body }),
  };
}

function versionError(version, current, required) {
  if (!version) return required ? error(400, "INVALID_REQUEST") : undefined;
  return version === current ? undefined : error(409, "COURSE_CONTENT_CHANGED");
}

function recordVisit(body, section, learningVisit, replayedVisits) {
  const invalidVersion = versionError(body?.contentId, section.contentId, true);
  if (invalidVersion) return invalidVersion;
  if (!body?.visitId || body.courseId !== section.courseId) return error(400, "INVALID_REQUEST");

  const previous = replayedVisits.get(body.visitId);
  const entry = [body.courseId, body.contentId, body.sectionId ?? null].join("/");
  if (previous && previous !== entry) return error(409, "IDEMPOTENCY_CONFLICT");
  if (body.sectionId !== undefined && body.sectionId !== learningVisit.sectionId) {
    return error(404, "SECTION_NOT_FOUND");
  }
  replayedVisits.set(body.visitId, entry);
  return response(204);
}

function readSection(search, section, tooLarge) {
  const validate = search.get("validateOnly") === "true";
  const budget = search.get("maxBytes");
  if (validate && budget !== null) return error(400, "INVALID_REQUEST");

  const invalidVersion = versionError(search.get("contentId"), section.contentId, validate);
  if (invalidVersion) return invalidVersion;
  if (validate) return response(204);
  if (budget !== null) {
    if (!/^[0-9]+$/u.test(budget) || !Number.isSafeInteger(Number(budget))) {
      return error(400, "INVALID_REQUEST");
    }
    return response(200, Number(budget) < section.prefetchBytes ? tooLarge : section);
  }

  const loaded = { ...section };
  delete loaded.prefetchBytes;
  return response(200, loaded);
}

// Same-origin test double. This module is not exported by the application packages.
export function fixtureApi(fixtures) {
  const { section, tooLarge, learningVisit, materialOpen } = fixtures.named;
  const sectionPath = `/api/v1/courses/${section.courseId}/sections/${section.sectionId}`;
  const materials = materialOpenFixture(materialOpen);
  const replayedVisits = new Map();

  function dispatch({
    method = "GET",
    url,
    authenticated = true,
    courseIsOnline = true,
    materialIsAvailable = true,
    actorId = materialOpen.actorId,
    body,
  }) {
    const { pathname, searchParams } = new URL(url, "https://fixture.invalid");
    const isVisit = method === "POST" && pathname === "/api/v1/learning/visits";
    const target = method === "GET" ? materials.targetFor(pathname) : undefined;
    const isSection = method === "GET" && pathname === sectionPath;
    if (!isVisit && !isSection && !target) return undefined;
    if (!authenticated) return error(401, "AUTHENTICATION_REQUIRED");
    if (target?.source === "DIRECT_LINK") {
      return materials.open(target, searchParams, actorId, materialIsAvailable);
    }
    if (!courseIsOnline) return error(404, "COURSE_NOT_FOUND");
    if (isVisit) return recordVisit(body, section, learningVisit, replayedVisits);
    if (target) return materials.open(target, searchParams, actorId, materialIsAvailable);
    return readSection(searchParams, section, tooLarge);
  }

  return Object.assign(dispatch, { committedMaterialFacts: materials.committedFacts });
}
