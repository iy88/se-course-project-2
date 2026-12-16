import { materialSettings } from "../../../../../material-settings";
import type { MaterialUploadTicket } from "@project2/api-client/material";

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

function uploadStatus(
  ticket: MaterialUploadTicket,
  file: File,
  onProgress: (percent: number) => void,
): Promise<number | undefined> {
  return new Promise((resolve, reject) => {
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
 * Sends the file straight to the signed object address. The session cookie is never attached, and
 * a lost or failed response is not retried here: the confirmation call is authoritative because a
 * PUT whose response was lost may already have stored the object.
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
