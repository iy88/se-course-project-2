import type { MaterialUploadTicket } from "@project2/api-client/material";
import { api } from "../../api";
import { fileStem } from "../../material-labels";
import { fileChecksum, uploadAndConfirmObject } from "./material-upload";

export type UploadMode = "new" | "version";

export type PanelUploadStage =
  | "queued"
  | "hashing"
  | "issuing"
  | "uploading"
  | "confirming"
  | "ready"
  | "submitting"
  | "submitted"
  | "failed";

export type PanelUploadItem = {
  id: string;
  key: string;
  file: File;
  name: string;
  checksum?: string;
  progress: number;
  stage: PanelUploadStage;
  error?: string;
  materialId?: string;
  versionId?: string;
  fileId?: string;
  uploadContext?: UploadContext;
};

export type UploadContext = {
  mode: UploadMode;
  materialId?: string;
  versionNote: string;
};

export function newUploadItem(file: File, baseName: string): PanelUploadItem {
  const stem = fileStem(file.name);
  return {
    id: crypto.randomUUID(),
    // Each file keeps its own key, so a retry of one item cannot create a second material.
    key: crypto.randomUUID(),
    file,
    name: baseName.trim() === "" ? stem : `${baseName.trim()} ${stem}`,
    progress: 0,
    stage: "queued",
  };
}

/**
 * Creates or replaces one material file, uploads it directly to storage and confirms it. The item
 * key makes a retried request reuse the same material instead of creating a second one.
 */
export async function runUpload(
  item: PanelUploadItem,
  context: UploadContext,
  patch: (id: string, changes: Partial<PanelUploadItem>) => void,
): Promise<void> {
  patch(item.id, { stage: "hashing", error: undefined, progress: 0 });
  const checksum =
    item.checksum ??
    (await fileChecksum(item.file, (percent) => patch(item.id, { progress: percent })));
  patch(item.id, { checksum, progress: 100, stage: "issuing" });
  const file = {
    fileName: item.file.name,
    mediaType: item.file.type === "" ? "application/octet-stream" : item.file.type,
    sizeBytes: item.file.size,
    checksumAlgorithm: "SHA-256",
    checksum,
  };
  const uploaded = await uploadTicket(item, context, file);
  patch(item.id, {
    stage: "uploading",
    progress: 0,
    versionId: uploaded.versionId,
    materialId: uploaded.materialId,
    fileId: uploaded.ticket.fileId,
  });
  await uploadAndConfirmObject(
    uploaded.ticket,
    item.file,
    () =>
      api.materials.confirmMaterialUpload(uploaded.ticket.fileId, {
        uploadId: uploaded.ticket.uploadId,
      }),
    {
      onProgress: (percent) => patch(item.id, { progress: percent }),
      onConfirming: () => patch(item.id, { stage: "confirming" }),
    },
  );
  patch(item.id, { stage: "ready" });
}

async function uploadTicket(
  item: PanelUploadItem,
  context: UploadContext,
  file: {
    fileName: string;
    mediaType: string;
    sizeBytes: number;
    checksumAlgorithm: string;
    checksum: string;
  },
): Promise<{ ticket: MaterialUploadTicket; versionId: string; materialId: string }> {
  if (context.mode === "new") {
    const created = await api.materials.createMaterial(
      { name: item.name, versionNote: context.versionNote, file },
      item.key,
    );
    return { ticket: created.upload, versionId: created.versionId, materialId: created.materialId };
  }
  if (item.versionId !== undefined) {
    // A retry reuses the candidate version and replaces the file it already issued.
    const ticket = await api.materials.issueMaterialFile(item.versionId, {
      ...file,
      ...(item.fileId === undefined ? {} : { replaceFileId: item.fileId }),
    });
    const materialId = context.materialId ?? item.materialId;
    if (materialId === undefined) throw new Error("请先选择要上传新版本的资料。");
    return { ticket, versionId: item.versionId, materialId };
  }
  if (context.materialId === undefined) throw new Error("请先选择要上传新版本的资料。");
  const created = await api.materials.createMaterialVersion(context.materialId, {
    versionNote: context.versionNote,
    file,
  });
  return { ticket: created.upload, versionId: created.versionId, materialId: created.materialId };
}
