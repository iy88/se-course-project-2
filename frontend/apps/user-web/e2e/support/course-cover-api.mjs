import { randomUUID } from "node:crypto";

export const coverStorageOrigin = "https://course-cover-uploads.example.test";

function courseNotFound(helpers) {
  return helpers.courseNotFound();
}

function coverUpload(state, request, helpers) {
  const match = /^\/courses\/([^/]+)\/draft\/cover-uploads$/.exec(request.path);
  if (!match || request.method !== "POST") return undefined;
  const courseId = decodeURIComponent(match[1]);
  if (!state.drafts.has(courseId)) return courseNotFound(helpers);
  const sizeBytes = request.body?.sizeBytes;
  const mediaType = request.body?.mediaType;
  if (
    !Number.isInteger(sizeBytes) ||
    sizeBytes < 1 ||
    sizeBytes > 5 * 1024 * 1024 ||
    !["image/jpeg", "image/png"].includes(mediaType)
  ) {
    return helpers.failure(422, "INVALID_COVER_UPLOAD", "封面图片不符合要求。");
  }
  const uploadId = randomUUID();
  state.coverUploads.set(uploadId, { courseId, mediaType, uploaded: false });
  return {
    status: 201,
    json: {
      uploadId,
      mediaType,
      putUrl: `${coverStorageOrigin}/course-cover-upload/${uploadId}`,
      requiredHeaders: { "Content-Type": mediaType },
      expiresAt: helpers.now,
    },
  };
}

function coverPut(state, request, helpers) {
  const match = /^\/course-cover-upload\/([^/]+)$/.exec(request.path);
  if (!match || request.method !== "PUT") return undefined;
  const pending = state.coverUploads.get(decodeURIComponent(match[1]));
  if (!pending) return helpers.failure(404, "UPLOAD_NOT_FOUND", "上传不存在。");
  pending.uploaded = true;
  return { status: 200, body: "" };
}

function draftCover(state, request, helpers) {
  const match = /^\/courses\/([^/]+)\/draft\/cover$/.exec(request.path);
  if (!match || request.method !== "PUT") return undefined;
  const courseId = decodeURIComponent(match[1]);
  const current = state.drafts.get(courseId);
  if (!current) return courseNotFound(helpers);
  if (request.body?.draftRevision !== current.draftRevision) return helpers.revisionConflict();
  if (request.body.uploadId == null) {
    current.cover = null;
  } else {
    const pending = state.coverUploads.get(request.body.uploadId);
    if (
      !pending ||
      pending.courseId !== courseId ||
      !pending.uploaded ||
      pending.mediaType !== request.body.mediaType
    ) {
      return helpers.failure(409, "COVER_UPLOAD_NOT_FOUND", "封面图片尚未上传。");
    }
    current.cover = `/api/v1/courses/${courseId}/covers/${current.contentId}?v=${request.body.uploadId.slice(0, 8)}`;
  }
  current.draftRevision += 1;
  return { status: 200, json: { draftRevision: current.draftRevision } };
}

function coverImage(request, helpers) {
  if (request.method !== "GET" || !/^\/courses\/[^/]+\/covers\/[^/]+$/.test(request.path)) {
    return undefined;
  }
  return { status: 200, headers: { "content-type": "image/png" }, body: helpers.pngBytes };
}

export function handleCoverRequest(state, request, helpers) {
  return (
    coverUpload(state, request, helpers) ||
    coverPut(state, request, helpers) ||
    draftCover(state, request, helpers) ||
    coverImage(request, helpers)
  );
}
