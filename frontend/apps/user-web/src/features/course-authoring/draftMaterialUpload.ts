import { uploadAndConfirmMaterial } from "@project2/api-client/material";
import type { components } from "@project2/api-client";
import { materialSettings } from "../../../../../material-settings";
import { courseAuthoringApi, type PickerMaterialRow } from "./api";

type MaterialFileInput = components["schemas"]["MaterialFileInput"];

const mediaTypesByExtension: Record<string, string> = {
  pdf: "application/pdf",
  png: "image/png",
  jpg: "image/jpeg",
  jpeg: "image/jpeg",
  docx: "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
  pptx: "application/vnd.openxmlformats-officedocument.presentationml.presentation",
  xlsx: "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
};

function mediaTypeFor(file: File): string {
  if (file.type !== "") return file.type;
  const extension = file.name.split(".").pop()?.toLowerCase() ?? "";
  return mediaTypesByExtension[extension] ?? "application/octet-stream";
}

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

async function fileChecksum(file: File, onProgress: (percent: number) => void): Promise<string> {
  const buffer = await readWithProgress(file, onProgress);
  const digest = await crypto.subtle.digest("SHA-256", buffer);
  return Array.from(new Uint8Array(digest), (byte) => byte.toString(16).padStart(2, "0")).join("");
}

async function fileInput(
  file: File,
  onProgress: (percent: number) => void,
): Promise<MaterialFileInput> {
  return {
    fileName: file.name,
    mediaType: mediaTypeFor(file),
    sizeBytes: file.size,
    checksumAlgorithm: "SHA-256",
    checksum: await fileChecksum(file, onProgress),
  };
}

export async function createDraftMaterialAndUpload(
  courseId: string,
  name: string,
  versionNote: string,
  file: File,
  idempotencyKey: string,
  onProgress: (percent: number) => void,
): Promise<PickerMaterialRow> {
  const input = await fileInput(file, onProgress);
  const created = await courseAuthoringApi.createDraftMaterial(
    courseId,
    { name, versionNote, file: input },
    idempotencyKey,
  );
  await uploadAndConfirmMaterial(
    created.upload,
    file,
    () => courseAuthoringApi.confirmMaterialUpload(created.upload.fileId, created.upload.uploadId),
    { idleTimeoutMs: materialSettings.uploadTimeoutMs, onProgress },
  );
  return {
    materialId: created.materialId,
    logicalFileId: created.materialId,
    fileName: file.name,
    mediaType: input.mediaType,
  };
}

export async function createMaterialVersionAndUpload(
  materialId: string,
  versionNote: string,
  file: File,
  onProgress: (percent: number) => void,
): Promise<void> {
  const input = await fileInput(file, onProgress);
  const created = await courseAuthoringApi.createMaterialVersion(materialId, {
    versionNote,
    file: input,
  });
  await uploadAndConfirmMaterial(
    created.upload,
    file,
    () => courseAuthoringApi.confirmMaterialUpload(created.upload.fileId, created.upload.uploadId),
    { idleTimeoutMs: materialSettings.uploadTimeoutMs, onProgress },
  );
}
