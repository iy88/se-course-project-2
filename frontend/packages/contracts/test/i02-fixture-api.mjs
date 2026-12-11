// Same-origin test double. This module is not exported by the application packages.
export function fixtureApi(fixtures) {
  const { section, tooLarge, learningVisit } = fixtures.named;
  const course = `/api/v1/courses/${section.courseId}`;
  const sectionPath = `${course}/sections/${section.sectionId}`;
  const referencePath = `${sectionPath}/references/${section.references[0].referenceId}/open`;
  const replayedVisits = new Map();
  const error = (status, code) => ({ status, body: { code, message: code } });
  const response = (status, body, headers = {}) => ({
    status,
    headers: { "Cache-Control": "private, no-store", ...headers },
    ...(body === undefined ? {} : { body }),
  });

  return ({ method = "GET", url, authenticated = true, courseIsOnline = true, body }) => {
    const { pathname, searchParams } = new URL(url, "https://fixture.invalid");
    const isVisit = method === "POST" && pathname === "/api/v1/learning/visits";
    if (!isVisit && (method !== "GET" || ![sectionPath, referencePath].includes(pathname)))
      return undefined;
    if (!authenticated) return error(401, "AUTHENTICATION_REQUIRED");
    if (!courseIsOnline) return error(404, "COURSE_NOT_FOUND");
    const validate = searchParams.get("validateOnly") === "true";
    const budget = searchParams.get("maxBytes");
    const version = isVisit ? body?.contentId : searchParams.get("contentId");
    if ((isVisit || validate || pathname === referencePath) && !version)
      return error(400, "INVALID_REQUEST");
    if (validate && budget !== null) return error(400, "INVALID_REQUEST");
    if (version && version !== section.contentId) return error(409, "COURSE_CONTENT_CHANGED");
    if (isVisit) {
      if (!body?.visitId || body.courseId !== section.courseId)
        return error(400, "INVALID_REQUEST");
      const previous = replayedVisits.get(body.visitId);
      const entry = [body.courseId, body.contentId, body.sectionId ?? null].join("/");
      if (previous && previous !== entry) return error(409, "IDEMPOTENCY_CONFLICT");
      if (body.sectionId !== undefined && body.sectionId !== learningVisit.sectionId) {
        return error(404, "SECTION_NOT_FOUND");
      }
      replayedVisits.set(body.visitId, entry);
      return response(204);
    }
    if (pathname === referencePath) {
      return response(302, undefined, { Location: "https://fixture.invalid/object.pdf" });
    }
    if (validate) return response(204);
    if (budget !== null) {
      if (!/^[0-9]+$/u.test(budget) || !Number.isSafeInteger(Number(budget))) {
        return error(400, "INVALID_REQUEST");
      }
      return Number(budget) < section.prefetchBytes
        ? response(200, tooLarge)
        : response(200, section);
    }
    const loaded = { ...section };
    delete loaded.prefetchBytes;
    return response(200, loaded);
  };
}
