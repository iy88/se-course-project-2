import type { ConfirmedDraftMaterial } from "@project2/api-client";
import { materialSettings } from "../../../../../material-settings";
import type { MaterialUploadTicket } from "@project2/api-client/material";
import { api } from "../../api";

export type UploadStage = "queued" | "hashing" | "uploading" | "confirming" | "ready" | "failed";

export type MaterialUploadItem = {
  id: string;
  key: string;
  file: File;
  checksum?: string;
  progress: number;
  stage: UploadStage;
  error?: string;
  inserted: boolean;
};

function readWithProgress(file: File, onProgress: (percent: number) => void): Promise<ArrayBuffer> {
  return new Promise((resolve, reject) => {
    const reader = new FileReader();
    reader.onprogress = (event) => {
      if (event.lengthComputable && event.total > 0) {
        onProgress(Math.min(100, Math.round((event.loaded / event.total) * 100)));
      }
    };
    reader.onload = () => {
      onProgress(100);
      if (reader.result instanceof ArrayBuffer) resolve(reader.result);
      else reject(new Error("无法读取所选文件。"));
    };
    reader.onerror = () => reject(new Error("无法读取所选文件。"));
    reader.readAsArrayBuffer(file);
  });
}

/** Computes the SHA-256 digest the server checks against the stored object. */
export async function fileChecksum(
  file: File,
  onProgress: (percent: number) => void,
): Promise<string> {
  const buffer = await readWithProgress(file, onProgress);
  const digest = await crypto.subtle.digest("SHA-256", buffer);
  return Array.from(new Uint8Array(digest), (byte) => byte.toString(16).padStart(2, "0")).join("");
}

function uploadStatus(
  ticket: MaterialUploadTicket,
  file: File,
  onProgress: (percent: number) => void,
) {
  return new Promise<number | undefined>((resolve, reject) => {
    let target: URL;
    try {
      target = new URL(ticket.putUrl);
    } catch {
      reject(new Error("上传地址不可用，请重新申请上传。"));
      return;
    }
    if (target.protocol !== "https:" || target.username !== "" || target.password !== "") {
      reject(new Error("上传地址不可用，请重新申请上传。"));
      return;
    }
    const request = new XMLHttpRequest();
    request.open("PUT", target);
    request.timeout = materialSettings.uploadTimeoutMs;
    request.withCredentials = false;
    for (const [name, value] of Object.entries(ticket.requiredHeaders)) {
      request.setRequestHeader(name, value);
    }
    request.upload.onprogress = (event) => {
      if (event.lengthComputable && event.total > 0) {
        onProgress(Math.min(100, Math.round((event.loaded / event.total) * 100)));
      }
    };
    request.onload = () => resolve(request.status);
    request.onerror = () => resolve(undefined);
    request.ontimeout = () => resolve(undefined);
    request.send(file);
  });
}

/**
 * Sends the file straight to the signed object address without the session cookie. A lost or
 * failed response is not retried here: confirmation decides, because the object may already exist.
 */
export async function putObject(
  ticket: MaterialUploadTicket,
  file: File,
  onProgress: (percent: number) => void = () => undefined,
): Promise<void> {
  const status = await uploadStatus(ticket, file, onProgress);
  if (status !== undefined && status >= 400 && status < 500 && status !== 409 && status !== 412) {
    throw new Error("存储拒绝了本次上传，请重试。");
  }
}

export function materialNameForFile(file: File): string {
  const dot = file.name.lastIndexOf(".");
  return dot > 0 ? file.name.slice(0, dot) : file.name;
}

export function formatFileSize(bytes: number): string {
  if (bytes < 1024) return `${bytes} B`;
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`;
  return `${(bytes / (1024 * 1024)).toFixed(1)} MB`;
}

export function newMaterialUploadItem(file: File): MaterialUploadItem {
  return {
    id: crypto.randomUUID(),
    key: crypto.randomUUID(),
    file,
    progress: 0,
    stage: "queued",
    inserted: false,
  };
}

/**
 * Creates one material per file with an idempotency key, uploads to OSS and confirms. A retry
 * reuses the same key, so a lost response never creates a second material or reinserts a
 * successfully confirmed file.
 */
export async function uploadMaterialItem(
  item: MaterialUploadItem,
  patch: (changes: Partial<MaterialUploadItem>) => void,
): Promise<ConfirmedDraftMaterial> {
  patch({ stage: "hashing", error: undefined, progress: 0 });
  const checksum =
    item.checksum ?? (await fileChecksum(item.file, (percent) => patch({ progress: percent })));
  patch({ checksum, progress: 100, stage: "uploading" });
  const mediaType = item.file.type === "" ? "application/octet-stream" : item.file.type;
  const created = await api.materials.createMaterial(
    {
      name: materialNameForFile(item.file),
      versionNote: "初稿",
      file: {
        fileName: item.file.name,
        mediaType,
        sizeBytes: item.file.size,
        checksumAlgorithm: "SHA-256",
        checksum,
      },
    },
    item.key,
  );
  await putObject(created.upload, item.file, (percent) => patch({ progress: percent }));
  patch({ stage: "confirming" });
  await api.materials.confirmMaterialUpload(created.upload.fileId, {
    uploadId: created.upload.uploadId,
  });
  return {
    materialId: created.materialId,
    logicalFileId: created.materialId,
    fileName: created.upload.fileName,
    mediaType,
  };
}
