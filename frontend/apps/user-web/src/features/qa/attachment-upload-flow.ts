import { ApiError, type QaAttachmentView } from "@project2/api-client";
import { api } from "../../api";
import { componentErrorMessage } from "./qa-component-utils";

export type PendingUploadStatus = "hashing" | "uploading" | "confirming" | "error";

export type PendingUpload = {
  key: string;
  file: File;
  status: PendingUploadStatus;
  progress?: number;
  error?: string;
};

type UploadTicket = {
  uploadId: string;
  putUrl: string;
  requiredHeaders: Record<string, string>;
  uploadExpiresAt: string;
};

export type UploadTask = {
  key: string;
  file: File;
  scope: number;
  requestId: string;
  checksum?: string;
  mediaType?: string;
  ticket?: UploadTicket;
  needsConfirmReplay: boolean;
};

type ConfirmOutcome =
  | { kind: "confirmed"; view: QaAttachmentView }
  | { kind: "not-found" }
  | { kind: "unknown"; error: unknown }
  | { kind: "failed"; error: unknown };

export type UploadRunDeps = {
  targetSession: () => Promise<string | null>;
  isCurrent: (scope: number, target: string) => boolean;
  updatePending: (key: string, patch: Partial<PendingUpload>) => void;
  commitConfirmed: (
    key: string,
    confirmed: QaAttachmentView,
    scope: number,
    target: string,
  ) => void;
};

type UploadContext = {
  task: UploadTask;
  target: string;
  deps: UploadRunDeps;
  stale: () => boolean;
  fail: (message: string) => void;
};

const attachmentTypes = new Map([
  [".pdf", "application/pdf"],
  [".docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document"],
  [".pptx", "application/vnd.openxmlformats-officedocument.presentationml.presentation"],
  [".xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"],
  [".txt", "text/plain"],
  [".md", "text/markdown"],
  [".csv", "text/csv"],
  [".png", "image/png"],
  [".jpg", "image/jpeg"],
  [".jpeg", "image/jpeg"],
]);
const mediaTypes = new Set(attachmentTypes.values());
export const attachmentAccept = [...attachmentTypes.keys(), ...mediaTypes].join(",");
export const attachmentFormats = [...attachmentTypes.keys()]
  .map((ext) => ext.slice(1).toUpperCase())
  .join("、");

function mediaTypeOf(file: File): string {
  const ext = file.name.slice(file.name.lastIndexOf(".")).toLowerCase();
  return file.type.trim() || attachmentTypes.get(ext) || "application/octet-stream";
}

export function supportsAttachment(file: File) {
  return mediaTypes.has(mediaTypeOf(file));
}

async function sha256Hex(file: File): Promise<string> {
  const digest = await crypto.subtle.digest("SHA-256", await file.arrayBuffer());
  return [...new Uint8Array(digest)].map((value) => value.toString(16).padStart(2, "0")).join("");
}

function isNotUploaded(error: unknown): boolean {
  if (!(error instanceof ApiError)) return false;
  return (
    error.status === 404 ||
    error.code === "QA_NOT_FOUND" ||
    error.code === "UPLOAD_NOT_FOUND" ||
    error.code === "UPLOAD_NOT_CONFIRMED"
  );
}

function isUnknownStorage(error: unknown): boolean {
  if (!(error instanceof ApiError)) return true;
  return error.status === undefined || error.status >= 500 || error.status === 429;
}

function isExpiredTicket(ticket: UploadTicket): boolean {
  const expiry = Date.parse(ticket.uploadExpiresAt);
  return !Number.isFinite(expiry) || Date.now() >= expiry;
}

export function mergeAttachmentValue(
  current: QaAttachmentView[],
  confirmed: QaAttachmentView,
): QaAttachmentView[] {
  if (current.some((item) => item.attachmentId === confirmed.attachmentId)) {
    return current.map((item) => (item.attachmentId === confirmed.attachmentId ? confirmed : item));
  }
  return [...current, confirmed];
}

function putFileWithProgress(
  ticket: UploadTicket,
  file: File,
  onProgress: (percent: number) => void,
): Promise<{ ok: boolean; status: number | null }> {
  return new Promise((resolve) => {
    const xhr = new XMLHttpRequest();
    xhr.open("PUT", ticket.putUrl, true);
    // Signed OSS uploads use only their bound headers; never leak app cookies or CSRF tokens.
    xhr.withCredentials = false;
    for (const [name, value] of Object.entries(ticket.requiredHeaders)) {
      xhr.setRequestHeader(name, value);
    }
    xhr.upload.onprogress = (event) => {
      if (!event.lengthComputable || event.total <= 0) return;
      onProgress(Math.max(0, Math.min(100, Math.round((event.loaded / event.total) * 100))));
    };
    xhr.onload = () => resolve({ ok: xhr.status >= 200 && xhr.status < 300, status: xhr.status });
    xhr.onerror = () => resolve({ ok: false, status: null });
    xhr.onabort = () => resolve({ ok: false, status: null });
    xhr.ontimeout = () => resolve({ ok: false, status: null });
    xhr.send(file);
  });
}

async function confirmUploadTask(task: UploadTask, target: string): Promise<ConfirmOutcome> {
  if (!task.ticket) return { kind: "failed", error: new Error("缺少上传票据，请重试。") };
  try {
    const view = await api.qa.confirmAttachmentUpload(target, task.ticket.uploadId);
    return { kind: "confirmed", view };
  } catch (error) {
    if (isNotUploaded(error)) return { kind: "not-found" };
    if (isUnknownStorage(error)) return { kind: "unknown", error };
    return { kind: "failed", error };
  }
}

async function beginUploadTicket(task: UploadTask, target: string): Promise<void> {
  if (!task.checksum) task.checksum = await sha256Hex(task.file);
  if (!task.mediaType) task.mediaType = mediaTypeOf(task.file);
  task.ticket = await api.qa.beginAttachmentUpload(target, {
    requestId: task.requestId,
    filename: task.file.name,
    fileSpec: {
      mediaType: task.mediaType,
      sizeBytes: task.file.size,
      checksumAlgorithm: "SHA-256",
      checksum: task.checksum,
    },
  });
}

async function cacheFileIdentity(task: UploadTask): Promise<void> {
  if (!task.checksum) task.checksum = await sha256Hex(task.file);
  if (!task.mediaType) task.mediaType = mediaTypeOf(task.file);
}

async function replayPendingConfirm(context: UploadContext): Promise<boolean> {
  const { task, target, deps, stale, fail } = context;
  deps.updatePending(task.key, { status: "confirming" });
  const replay = await confirmUploadTask(task, target);
  if (stale()) return true;
  if (replay.kind === "confirmed") {
    deps.commitConfirmed(task.key, replay.view, task.scope, target);
    return true;
  }
  if (replay.kind === "unknown") {
    fail("附件服务暂不可用，请稍后重试。");
    return true;
  }
  if (replay.kind === "failed") {
    fail(componentErrorMessage(replay.error));
    return true;
  }
  task.needsConfirmReplay = false;
  return false;
}

async function refreshExpiredTicket(context: UploadContext): Promise<boolean> {
  const { task, target, deps, stale, fail } = context;
  if (!task.ticket || !isExpiredTicket(task.ticket)) return false;
  deps.updatePending(task.key, { status: "uploading", progress: 0 });
  await beginUploadTicket(task, target);
  const ticket = task.ticket;
  if (stale() || !ticket) return true;
  if (isExpiredTicket(ticket)) {
    fail("上传链接已过期，请重试。");
    return true;
  }
  return false;
}

async function confirmAfterPut(context: UploadContext): Promise<void> {
  const { task, target, deps, stale, fail } = context;
  deps.updatePending(task.key, { status: "confirming", progress: 100 });
  task.needsConfirmReplay = true;
  const confirmed = await confirmUploadTask(task, target);
  if (stale()) return;
  if (confirmed.kind === "confirmed") {
    deps.commitConfirmed(task.key, confirmed.view, task.scope, target);
    return;
  }
  if (confirmed.kind === "not-found") {
    task.needsConfirmReplay = false;
    fail("附件上传失败，请重试。");
    return;
  }
  if (confirmed.kind === "unknown") {
    fail("附件服务暂不可用，请稍后重试。");
    return;
  }
  task.needsConfirmReplay = false;
  fail(componentErrorMessage(confirmed.error));
}

async function replayAfterPutFailure(context: UploadContext): Promise<void> {
  const { task, target, deps, stale, fail } = context;
  task.needsConfirmReplay = true;
  const replay = await confirmUploadTask(task, target);
  if (stale()) return;
  if (replay.kind === "confirmed") {
    deps.commitConfirmed(task.key, replay.view, task.scope, target);
    return;
  }
  if (replay.kind === "unknown") {
    fail("附件服务暂不可用，请稍后重试。");
    return;
  }
  if (replay.kind === "not-found") {
    task.needsConfirmReplay = false;
    fail("附件上传失败，请重试。");
    return;
  }
  fail(componentErrorMessage(replay.error));
}

async function uploadTaskFile(context: UploadContext): Promise<void> {
  const { task, target, deps, stale } = context;
  await cacheFileIdentity(task);
  if (stale()) return;
  if (!task.ticket) await beginUploadTicket(task, target);
  if (stale()) return;
  if (task.needsConfirmReplay && (await replayPendingConfirm(context))) return;
  if (!task.ticket) await beginUploadTicket(task, target);
  if (!task.ticket || stale()) return;
  if (await refreshExpiredTicket(context)) return;
  deps.updatePending(task.key, { status: "uploading", progress: 0, error: undefined });
  const ticket = task.ticket;
  const put = await putFileWithProgress(ticket, task.file, (progress) => {
    if (!stale()) deps.updatePending(task.key, { progress });
  });
  if (stale()) return;
  if (put.ok) {
    await confirmAfterPut(context);
    return;
  }
  await replayAfterPutFailure(context);
}

export async function runUploadTask(task: UploadTask, deps: UploadRunDeps): Promise<void> {
  const { key, scope } = task;
  const staleFor = (target: string) => !deps.isCurrent(scope, target);
  deps.updatePending(key, { status: "hashing", error: undefined, progress: 0 });
  if (task.file.size <= 0) {
    deps.updatePending(key, { status: "error", error: "不能上传空文件。" });
    return;
  }
  const target = await deps.targetSession();
  if (!target) {
    deps.updatePending(key, { status: "error", error: "会话创建失败，请重试。" });
    return;
  }
  if (staleFor(target)) return;
  const context: UploadContext = {
    task,
    target,
    deps,
    stale: () => staleFor(target),
    fail: (message) => {
      if (!staleFor(target)) deps.updatePending(key, { status: "error", error: message });
    },
  };
  try {
    await uploadTaskFile(context);
  } catch (error) {
    context.fail(componentErrorMessage(error));
  }
}
