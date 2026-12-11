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

function openReference(search, section) {
  const invalidVersion = versionError(search.get("contentId"), section.contentId, true);
  return (
    invalidVersion ?? response(302, undefined, { Location: "https://fixture.invalid/object.pdf" })
  );
}

// Same-origin test double. This module is not exported by the application packages.
export function fixtureApi(fixtures) {
  const { section, tooLarge, learningVisit } = fixtures.named;
  const sectionPath = `/api/v1/courses/${section.courseId}/sections/${section.sectionId}`;
  const referencePath = `${sectionPath}/references/${section.references[0].referenceId}/open`;
  const replayedVisits = new Map();

  return ({ method = "GET", url, authenticated = true, courseIsOnline = true, body }) => {
    const { pathname, searchParams } = new URL(url, "https://fixture.invalid");
    const isVisit = method === "POST" && pathname === "/api/v1/learning/visits";
    if (!isVisit && (method !== "GET" || ![sectionPath, referencePath].includes(pathname))) {
      return undefined;
    }
    if (!authenticated) return error(401, "AUTHENTICATION_REQUIRED");
    if (!courseIsOnline) return error(404, "COURSE_NOT_FOUND");
    if (isVisit) return recordVisit(body, section, learningVisit, replayedVisits);
    if (pathname === referencePath) return openReference(searchParams, section);
    return readSection(searchParams, section, tooLarge);
  };
}
