import { materialSettings } from "../../../../../material-settings";
import {
  putMaterialObject,
  uploadAndConfirmMaterial,
  type MaterialUploadTicket,
} from "@project2/api-client/material";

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
      if (reader.result instanceof ArrayBuffer) {
        resolve(reader.result);
      } else {
        reject(new Error("无法读取所选文件。"));
      }
    };
    reader.onerror = () => reject(new Error("无法读取所选文件。"));
    reader.readAsArrayBuffer(file);
  });
}

/**
 * Hashes one selected file. Reading is the only phase with measurable progress; the digest itself
 * is a single pass, so the reported percentage is the read that feeds it.
 */
export async function fileChecksum(
  file: File,
  onProgress: (percent: number) => void,
): Promise<string> {
  const buffer = await readWithProgress(file, onProgress);
  const digest = await crypto.subtle.digest("SHA-256", buffer);
  return Array.from(new Uint8Array(digest), (byte) => byte.toString(16).padStart(2, "0")).join("");
}

/**
 * Sends the file straight to the signed object address. The session cookie is never attached, and
 * a lost or failed response is not retried here: the confirmation call is authoritative because a
 * PUT whose response was lost may already have stored the object.
 */
export async function putObject(
  ticket: MaterialUploadTicket,
  file: File,
  onProgress: (percent: number) => void = () => undefined,
): Promise<void> {
  await putMaterialObject(ticket, file, {
    idleTimeoutMs: materialSettings.uploadTimeoutMs,
    onProgress,
  });
}

/** Uploads one file and keeps server confirmation authoritative for lost or stalled responses. */
export async function uploadAndConfirmObject(
  ticket: MaterialUploadTicket,
  file: File,
  confirm: () => Promise<unknown>,
  options: {
    onProgress?: (percent: number) => void;
    onConfirming?: () => void;
  } = {},
): Promise<void> {
  await uploadAndConfirmMaterial(ticket, file, confirm, {
    idleTimeoutMs: materialSettings.uploadTimeoutMs,
    ...options,
  });
}
