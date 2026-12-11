// TODO(#78, #79, #80): remove this temporary HTTP double when real integration is available.
const reply = (status, body) => ({ status, body });
const error = (status, code) => reply(status, { code, message: code });

function draftHandlers(courseId) {
  let draftRevision;
  const create = (body) => {
    if (!body?.name) return error(400, "INVALID_REQUEST");
    draftRevision = 0;
    return reply(201, { courseId, draftRevision });
  };
  const change = (field) => (body) => {
    if (draftRevision === undefined) return error(404, "COURSE_NOT_FOUND");
    if (body?.draftRevision !== draftRevision) return error(409, "DRAFT_REVISION_CONFLICT");
    if (field && !Array.isArray(body?.[field])) return error(400, "INVALID_REQUEST");
    draftRevision += 1;
    return reply(200, { draftRevision, ...(field ? { [field]: body[field] } : {}) });
  };
  return { create, change };
}

function uploadHandler(writes) {
  let confirmed = false;
  return (body) => {
    if (body?.uploadId !== writes.confirm.uploadId)
      return error(409, confirmed ? "UPLOAD_MISMATCH" : "UPLOAD_NOT_FOUND");
    confirmed = true;
    return reply(200, writes.confirmed);
  };
}

function restrictMaterial(materialId, body) {
  if (typeof body?.restrictNewBinding !== "boolean") return error(400, "INVALID_REQUEST");
  return reply(200, { materialId, restrictNewBinding: body.restrictNewBinding });
}

export function businessFixture({ section, writes }) {
  const coursePath = `/api/v1/courses/${section.courseId}/draft`;
  const materialPath = `/api/v1/materials/${writes.materialCount.objectId}`;
  const draft = draftHandlers(section.courseId);
  const routes = new Map([
    [
      `GET /api/v1/sections/${section.sectionId}/visit-count`,
      () => reply(200, writes.sectionCount),
    ],
    [`GET ${materialPath}/visit-count`, () => reply(200, writes.materialCount)],
    ["POST /api/v1/courses", draft.create],
    [`POST /api/v1/material-files/${writes.confirmed.fileId}/confirm`, uploadHandler(writes)],
    [
      `PUT ${materialPath}/restriction`,
      (body) => restrictMaterial(writes.materialCount.objectId, body),
    ],
    [`PUT ${coursePath}`, draft.change(null)],
    [`PUT ${coursePath}/structure`, draft.change("chapters")],
    [`PUT ${coursePath}/bindings`, draft.change("bindings")],
  ]);
  return ({ method, pathname, authenticated = true, canMaintain = true, body }) => {
    if (!authenticated) return error(401, "AUTHENTICATION_REQUIRED");
    if (method !== "GET" && !canMaintain) return error(403, "FORBIDDEN");
    const handler = routes.get(`${method} ${pathname}`);
    return handler ? handler(body) : error(404, "NOT_FOUND");
  };
}
