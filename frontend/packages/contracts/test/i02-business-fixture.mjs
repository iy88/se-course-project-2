// TODO(#78, #79, #80): remove this temporary cross-slice HTTP double when real integration is available.
// It is intentionally exported only from the test directory.
export function businessFixture({ section, writes }) {
  const coursePath = `/api/v1/courses/${section.courseId}/draft`;
  const materialId = writes.materialCount.objectId;
  let draftRevision;
  let confirmed = false;
  const reply = (status, body) => ({ status, body });
  const error = (status, code) => reply(status, { code, message: code });

  return ({ method, pathname, authenticated = true, canMaintain = true, body }) => {
    if (!authenticated) return error(401, "AUTHENTICATION_REQUIRED");
    if (method === "GET") {
      if (pathname === `/api/v1/sections/${section.sectionId}/visit-count`)
        return reply(200, writes.sectionCount);
      if (pathname === `/api/v1/materials/${materialId}/visit-count`)
        return reply(200, writes.materialCount);
      return error(404, "NOT_FOUND");
    }
    if (!canMaintain) return error(403, "FORBIDDEN");
    if (method === "POST" && pathname === "/api/v1/courses") {
      if (!body?.name) return error(400, "INVALID_REQUEST");
      draftRevision = 0;
      return reply(201, { courseId: section.courseId, draftRevision });
    }
    if (
      method === "POST" &&
      pathname === `/api/v1/material-files/${writes.confirmed.fileId}/confirm`
    ) {
      if (body?.uploadId !== writes.confirm.uploadId)
        return error(409, confirmed ? "UPLOAD_MISMATCH" : "UPLOAD_NOT_FOUND");
      confirmed = true;
      return reply(200, writes.confirmed);
    }
    if (method === "PUT" && pathname === `/api/v1/materials/${materialId}/restriction`) {
      if (typeof body?.restrictNewBinding !== "boolean") return error(400, "INVALID_REQUEST");
      return reply(200, { materialId, restrictNewBinding: body.restrictNewBinding });
    }
    if (
      method === "PUT" &&
      [coursePath, `${coursePath}/structure`, `${coursePath}/bindings`].includes(pathname)
    ) {
      if (draftRevision === undefined) return error(404, "COURSE_NOT_FOUND");
      if (body?.draftRevision !== draftRevision) return error(409, "DRAFT_REVISION_CONFLICT");
      const field = pathname.endsWith("/structure")
        ? "chapters"
        : pathname.endsWith("/bindings")
          ? "bindings"
          : null;
      if (field && !Array.isArray(body?.[field])) return error(400, "INVALID_REQUEST");
      draftRevision += 1;
      return reply(200, { draftRevision, ...(field ? { [field]: body[field] } : {}) });
    }
    return error(404, "NOT_FOUND");
  };
}
