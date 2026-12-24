import { beginWrite } from "@project2/api-client/write-activity";
export const UPLOAD_CONFIRM_TIMEOUT_MS = 180_000;

declare const __OBJECT_UPLOAD_IDLE_TIMEOUT_MS__: number;

const defaultIdleTimeoutMs =
  typeof __OBJECT_UPLOAD_IDLE_TIMEOUT_MS__ === "number"
    ? __OBJECT_UPLOAD_IDLE_TIMEOUT_MS__
    : 45_000;

type ObjectUploadTicket = {
  putUrl: string;
  requiredHeaders: Record<string, string>;
};

export type ObjectUploadResult = {
  /** Absent when the signed destination did not return an identifiable response. */
  status?: number;
  /** True when the no-progress watchdog aborted the PUT. */
  timedOut: boolean;
};

export type ObjectUploadOptions = {
  idleTimeoutMs?: number;
  onProgress?: (percent: number) => void;
  /** Test seam; production uses the browser XMLHttpRequest. */
  createRequest?: () => XMLHttpRequest;
};

function signedUrl(raw: string): URL {
  const error = new Error("上传地址不可用，请重新申请上传。");
  let target: URL;
  try {
    target = new URL(raw);
  } catch {
    throw error;
  }
  if (
    target.protocol !== "https:" ||
    target.username ||
    target.password ||
    target.hash ||
    target.origin === globalThis.location?.origin
  ) {
    throw error;
  }
  return target;
}

/**
 * The watchdog starts before send and resets only when the transmitted byte count grows.
 * It stays armed after the last byte until the storage response arrives.
 */
export async function putObject(
  ticket: ObjectUploadTicket,
  file: Blob,
  options: ObjectUploadOptions = {},
): Promise<ObjectUploadResult> {
  const idleTimeoutMs = options.idleTimeoutMs ?? defaultIdleTimeoutMs;
  if (!Number.isFinite(idleTimeoutMs) || idleTimeoutMs < 1) {
    throw new TypeError("Expected a positive upload idle timeout.");
  }
  const target = signedUrl(ticket.putUrl);
  const request = options.createRequest ? options.createRequest() : new XMLHttpRequest();
  request.open("PUT", target);
  // The ticket is cross-origin, and both SPAs set the document referrer policy to no-referrer.
  request.withCredentials = false;
  for (const [name, value] of Object.entries(ticket.requiredHeaders)) {
    request.setRequestHeader(name, value);
  }

  const finishWrite = beginWrite();
  return new Promise<ObjectUploadResult>((resolve) => {
    let settled = false;
    let lastLoaded = 0;
    let timer: ReturnType<typeof setTimeout> | undefined;

    const finish = (status?: number, timedOut = false) => {
      if (settled) return;
      settled = true;
      clearTimeout(timer);
      resolve({ status, timedOut });
    };
    const arm = () => {
      clearTimeout(timer);
      timer = setTimeout(() => {
        finish(undefined, true);
        request.abort();
      }, idleTimeoutMs);
    };
    const observeProgress = (event: ProgressEvent) => {
      if (settled || event.loaded <= lastLoaded) return;
      lastLoaded = event.loaded;
      arm();
      if (event.lengthComputable && event.total > 0) {
        options.onProgress?.(Math.min(100, Math.round((event.loaded / event.total) * 100)));
      }
    };

    request.upload.onprogress = observeProgress;
    request.upload.onload = observeProgress;
    request.onload = () => {
      // XHR follows redirects. Only the signed destination can give a definitive result.
      finish(request.responseURL === target.href ? request.status : undefined);
    };
    request.onerror = () => finish();
    request.onabort = () => finish();
    request.ontimeout = () => finish();

    arm();
    try {
      request.send(file);
    } catch {
      finish();
    }
  }).finally(finishWrite);
}
