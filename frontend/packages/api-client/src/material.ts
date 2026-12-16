import type { Options } from "./index";
import type { components } from "@project2/contracts";

type Schemas = components["schemas"];

export type MaterialVersionStatus = Schemas["MaterialVersionStatus"];
export type MaterialWorkbenchRow = Schemas["MaterialWorkbenchRow"];
export type MaterialWorkbenchPage = Schemas["MaterialWorkbenchPage"];
export type PickerMaterialRow = Schemas["PickerMaterialRow"];
export type PickerMaterialPage = Schemas["PickerMaterialPage"];
export type MaterialManagementVersion = Schemas["MaterialManagementVersion"];
export type MaterialManagementView = Schemas["MaterialManagementView"];
export type MaterialFileView = Schemas["MaterialFileView"];
export type MaterialVersionView = Schemas["MaterialVersionView"];
export type MaterialVersionCreated = Schemas["MaterialVersionCreated"];
export type MaterialCreated = Schemas["MaterialCreated"];
export type MaterialUploadTicket = Schemas["MaterialUploadTicket"];
export type ConfirmedMaterialUpload = Schemas["ConfirmedMaterialUpload"];
export type MaterialExtractionView = Schemas["MaterialExtractionView"];
export type MaterialMaintainerView = Schemas["MaterialMaintainerView"];
export type MaterialRestrictionView = Schemas["MaterialRestrictionView"];
export type MaterialTakedownView = Schemas["MaterialTakedownView"];
export type MaterialTakedownImpact = Schemas["MaterialTakedownImpact"];
export type MaterialTakedownAccepted = Schemas["MaterialTakedownAccepted"];
export type MaterialTakedownDecided = Schemas["MaterialTakedownDecided"];
export type PublicationRetryAccepted = Schemas["PublicationRetryAccepted"];
export type MaterialOpenTakedown = Schemas["MaterialOpenTakedown"];

export type MaterialFileInput = Schemas["MaterialFileInput"];
export type MaterialCreateBody = Schemas["MaterialCreateRequest"];
export type MaterialVersionCreateBody = Schemas["MaterialVersionCreateRequest"];
export type MaterialFileReplacementBody = Schemas["MaterialFileReplacement"];
export type ConfirmMaterialUploadBody = Schemas["ConfirmMaterialUploadRequest"];
export type MaterialSubmitBody = Schemas["MaterialSubmitRequest"];
export type MaterialWithdrawalBody = Schemas["MaterialWithdrawalRequest"];
export type MaterialReviewDecisionBody = Schemas["MaterialReviewDecision"];
export type MaterialMaintainerChangeBody = Schemas["MaterialMaintainerChange"];
export type MaterialRestrictionBody = Schemas["MaterialRestrictionUpdate"];
export type MaterialTakedownSubmissionBody = Schemas["MaterialTakedownSubmission"];
export type MaterialTakedownConfirmationBody = Schemas["MaterialTakedownConfirmation"];
export type MaterialTakedownDecisionBody = Schemas["MaterialTakedownDecision"];
export type MaterialExtractionRetryBody = Schemas["MaterialExtractionRetry"];

type MaterialRequest = <T>(path: string, options?: Options) => Promise<T>;

// Must stay equal to the API base URL of the shared request wrapper above.
const apiPrefix = "/api/v1";
const uuid = /^[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}$/iu;

/** Encodes one published resource ID; anything that is not a UUID stays a client-side error. */
function resourceId(value: string): string {
  if (!uuid.test(value)) throw new TypeError("Expected a UUID resource identifier.");
  return encodeURIComponent(value);
}

function listQuery(page: number, size: number, keyword?: string, status?: MaterialVersionStatus) {
  const trimmed = keyword?.trim();
  return {
    page,
    size,
    ...(trimmed === undefined || trimmed === "" ? {} : { keyword: trimmed }),
    ...(status === undefined ? {} : { status }),
  };
}

function idempotencyHeader(key: string | undefined) {
  return key === undefined ? {} : { headers: { "Idempotency-Key": key } };
}

function materialQueryMethods(request: MaterialRequest) {
  const materials = "/materials";
  return {
    listMyManagedMaterials: (
      page: number,
      size: number,
      keyword?: string,
      status?: MaterialVersionStatus,
    ) =>
      request<MaterialWorkbenchPage>("/materials/management", {
        query: listQuery(page, size, keyword, status),
      }),
    listMaterialReviewQueue: (
      page: number,
      size: number,
      keyword?: string,
      status?: MaterialVersionStatus,
    ) =>
      request<MaterialWorkbenchPage>("/admin/material-reviews", {
        query: listQuery(page, size, keyword, status),
      }),
    getMaterialManagement: (materialId: string) =>
      request<MaterialManagementView>(`${materials}/${resourceId(materialId)}/management`),
    /**
     * Confirmed logical files a course draft may bind. The course slice verifies the current editor
     * and draft revision before this projection is returned, and no physical version or signature
     * is exposed.
     */
    listBindableDraftMaterials: (
      courseId: string,
      contentId: string,
      draftRevision: number,
      keyword?: string,
      page?: number,
      size?: number,
    ) => {
      if (!Number.isSafeInteger(draftRevision) || draftRevision < 0) {
        throw new TypeError("Expected a non-negative draft revision.");
      }
      const trimmed = keyword?.trim();
      return request<PickerMaterialPage>(
        `/courses/${resourceId(courseId)}/draft/material-options`,
        {
          query: {
            contentId: resourceId(contentId),
            draftRevision,
            ...(trimmed === undefined || trimmed === "" ? {} : { keyword: trimmed }),
            ...(page === undefined ? {} : { page }),
            ...(size === undefined ? {} : { size }),
          },
        },
      );
    },
  };
}

function materialAuthoringMethods(request: MaterialRequest) {
  const materials = "/materials";
  const versions = "/material-versions";
  return {
    createMaterial: (body: MaterialCreateBody, idempotencyKey?: string) =>
      request<MaterialCreated>(materials, {
        method: "POST",
        body,
        ...idempotencyHeader(idempotencyKey),
      }),
    createMaterialVersion: (materialId: string, body: MaterialVersionCreateBody) =>
      request<MaterialVersionCreated>(`${materials}/${resourceId(materialId)}/versions`, {
        method: "POST",
        body,
      }),
    issueMaterialFile: (versionId: string, body: MaterialFileReplacementBody) =>
      request<MaterialUploadTicket>(`${versions}/${resourceId(versionId)}/files`, {
        method: "POST",
        body,
      }),
    confirmMaterialUpload: (fileId: string, body: ConfirmMaterialUploadBody) =>
      request<ConfirmedMaterialUpload>(`/material-files/${resourceId(fileId)}/confirm`, {
        method: "POST",
        body,
        // Confirming hashes the uploaded original server-side; 10 s is too short for a near-limit file.
        timeout: 180_000,
      }),
    submitMaterialVersion: (
      versionId: string,
      body?: MaterialSubmitBody,
      idempotencyKey?: string,
    ) =>
      request<MaterialVersionView>(`${versions}/${resourceId(versionId)}/submit`, {
        method: "POST",
        ...(body === undefined ? {} : { body }),
        ...idempotencyHeader(idempotencyKey),
      }),
    withdrawMaterialVersion: (versionId: string, body?: MaterialWithdrawalBody) =>
      request<MaterialVersionView>(`${versions}/${resourceId(versionId)}/withdraw`, {
        method: "POST",
        ...(body === undefined ? {} : { body }),
      }),
  };
}

function materialReviewMethods(request: MaterialRequest) {
  const materials = "/materials";
  const versions = "/material-versions";
  return {
    decideMaterialReview: (versionId: string, body: MaterialReviewDecisionBody) =>
      request<MaterialManagementView>(`/material-reviews/${resourceId(versionId)}/decision`, {
        method: "POST",
        body,
      }),
    changeMaterialMaintainer: (materialId: string, body: MaterialMaintainerChangeBody) =>
      request<MaterialMaintainerView>(`${materials}/${resourceId(materialId)}/maintainer`, {
        method: "PUT",
        body,
      }),
    setMaterialRestriction: (materialId: string, body: MaterialRestrictionBody) =>
      request<MaterialRestrictionView>(`${materials}/${resourceId(materialId)}/restriction`, {
        method: "PUT",
        body,
      }),
    getMaterialExtraction: (materialId: string, versionId: string) =>
      request<MaterialExtractionView>(`${materials}/${resourceId(materialId)}/extraction`, {
        query: { versionId: resourceId(versionId) },
      }),
    /**
     * A retry answers 202 with a fresh attempt, or 200 with the current extraction when it is
     * already usable; both carry the same view, so the caller renders the result it receives.
     */
    retryMaterialExtraction: (versionId: string, body?: MaterialExtractionRetryBody) =>
      request<MaterialExtractionView>(`${versions}/${resourceId(versionId)}/extraction/retry`, {
        method: "POST",
        ...(body === undefined ? {} : { body }),
      }),
    /** A 202 only accepts the attempt; the current available version is not switched by it. */
    retryMaterialPublication: (versionId: string, idempotencyKey: string) =>
      request<PublicationRetryAccepted>(
        `/admin/material-publications/${resourceId(versionId)}/retry`,
        { method: "POST", ...idempotencyHeader(idempotencyKey) },
      ),
    /**
     * The preview answers 302 with a signed object URL and never falls back to the active version.
     * This returns the same-origin entry so the host can assign it and let the browser follow the
     * redirect, which keeps the session cookie and the CSRF-free GET semantics intact.
     */
    previewManagedMaterial: (versionId: string, fileId: string) =>
      `${apiPrefix}${versions}/${resourceId(versionId)}/preview?fileId=${resourceId(fileId)}`,
  };
}

function materialTakedownMethods(request: MaterialRequest) {
  const materials = "/materials";
  return {
    requestMaterialTakedown: (materialId: string, body: MaterialTakedownSubmissionBody) =>
      request<MaterialTakedownAccepted>(
        `${materials}/${resourceId(materialId)}/takedown-requests`,
        {
          method: "POST",
          body,
        },
      ),
    getMaterialTakedownImpact: (materialId: string, requestId: string) =>
      request<MaterialTakedownImpact>(
        `${materials}/${resourceId(materialId)}/takedown-requests/${resourceId(requestId)}/impact`,
      ),
    confirmMaterialTakedown: (requestId: string, body: MaterialTakedownConfirmationBody) =>
      request<MaterialTakedownView>(`/takedown-requests/${resourceId(requestId)}/confirmation`, {
        method: "POST",
        body,
      }),
    decideMaterialTakedown: (requestId: string, body: MaterialTakedownDecisionBody) =>
      request<MaterialTakedownDecided>(`/takedown-requests/${resourceId(requestId)}/decisions`, {
        method: "POST",
        body,
      }),
    withdrawMaterialTakedown: (requestId: string) =>
      request<MaterialTakedownView>(`/takedown-requests/${resourceId(requestId)}/withdraw`, {
        method: "POST",
      }),
  };
}

/**
 * Material lifecycle requests. Every call reuses the shared wrapper so Origin, CSRF and the error
 * shape stay identical to the account screens; the caller supplies an idempotency key where the
 * contract allows one so a repeated click maps to the same material or version.
 */
export function materialMethods(request: MaterialRequest) {
  return {
    ...materialQueryMethods(request),
    ...materialAuthoringMethods(request),
    ...materialReviewMethods(request),
    ...materialTakedownMethods(request),
  };
}

export type MaterialMethods = ReturnType<typeof materialMethods>;

export type MaterialObjectUploadResult = {
  /** Storage response status when one arrived; absent for network errors and idle aborts. */
  status?: number;
  /** True when the no-progress watchdog aborted the PUT request. */
  timedOut: boolean;
};

export type MaterialObjectUploadOptions = {
  /** Maximum wait without upload progress or a response before aborting the PUT. */
  idleTimeoutMs: number;
  onProgress?: (percent: number) => void;
  onConfirming?: () => void;
  /** Test seam; production uses the browser XMLHttpRequest. */
  createRequest?: () => XMLHttpRequest;
};

function positiveIdleTimeout(value: number): number {
  if (!Number.isFinite(value) || value < 1) {
    throw new TypeError("Expected a positive upload idle timeout.");
  }
  return value;
}

function hasHttpStatus(error: unknown): boolean {
  return (
    typeof error === "object" &&
    error !== null &&
    "status" in error &&
    typeof (error as { status?: unknown }).status === "number"
  );
}

/**
 * Sends one file to its signed HTTPS object URL without the session cookie. The idle watchdog
 * starts before send, resets only when the uploaded byte count actually grows, and stays armed
 * after the final upload frame so a response must still arrive within the configured window.
 * There is deliberately no absolute request timeout.
 */
export function putMaterialObject(
  ticket: MaterialUploadTicket,
  file: Blob,
  options: MaterialObjectUploadOptions,
): Promise<MaterialObjectUploadResult> {
  let idleTimeoutMs: number;
  try {
    idleTimeoutMs = positiveIdleTimeout(options.idleTimeoutMs);
  } catch (error) {
    return Promise.reject(error);
  }
  let target: URL;
  try {
    target = new URL(ticket.putUrl);
  } catch {
    return Promise.reject(new Error("上传地址不可用，请重新申请上传。"));
  }
  if (target.protocol !== "https:" || target.username !== "" || target.password !== "") {
    return Promise.reject(new Error("上传地址不可用，请重新申请上传。"));
  }

  return new Promise<MaterialObjectUploadResult>((resolve, reject) => {
    let request: XMLHttpRequest;
    try {
      request = options.createRequest ? options.createRequest() : new XMLHttpRequest();
      request.open("PUT", target);
      request.withCredentials = false;
      for (const [name, value] of Object.entries(ticket.requiredHeaders)) {
        request.setRequestHeader(name, value);
      }
    } catch (error) {
      reject(error);
      return;
    }

    let settled = false;
    let timedOut = false;
    let lastLoaded = 0;
    let timer: ReturnType<typeof setTimeout> | undefined;

    const clearTimer = () => {
      if (timer !== undefined) {
        clearTimeout(timer);
        timer = undefined;
      }
    };
    const finish = (status?: number) => {
      if (settled) return;
      settled = true;
      clearTimer();
      resolve({ status, timedOut });
    };
    const arm = () => {
      clearTimer();
      timer = setTimeout(() => {
        timer = undefined;
        if (settled) return;
        settled = true;
        timedOut = true;
        clearTimer();
        try {
          request.abort();
        } finally {
          resolve({ status: undefined, timedOut: true });
        }
      }, idleTimeoutMs);
    };

    request.upload.onprogress = (event) => {
      if (settled || event.loaded <= lastLoaded) return;
      lastLoaded = event.loaded;
      arm();
      if (event.lengthComputable && event.total > 0) {
        options.onProgress?.(Math.min(100, Math.round((event.loaded / event.total) * 100)));
      }
    };
    // Keep a finite idle window for the response after the final upload frame.
    request.upload.onload = () => {
      if (!settled) arm();
    };
    request.onload = () => finish(request.status);
    request.onerror = () => finish(undefined);
    request.onabort = () => finish(undefined);
    request.ontimeout = () => finish(undefined);

    arm();
    try {
      request.send(file);
    } catch {
      finish(undefined);
    }
  });
}

/**
 * Uploads a material file and lets the server confirmation decide the outcome even when the PUT
 * response was lost or aborted. A storage rejection keeps its own message; a non-HTTP confirmation
 * failure stops the flow with clear guidance, while explicit server rejections stay untouched.
 */
export async function uploadAndConfirmMaterial(
  ticket: MaterialUploadTicket,
  file: Blob,
  confirm: () => Promise<unknown>,
  options: MaterialObjectUploadOptions,
): Promise<void> {
  const result = await putMaterialObject(ticket, file, options);
  if (
    result.status !== undefined &&
    result.status >= 400 &&
    result.status < 500 &&
    result.status !== 409 &&
    result.status !== 412
  ) {
    throw new Error("存储拒绝了本次上传，请重试。");
  }
  options.onConfirming?.();
  try {
    await confirm();
  } catch (error) {
    const objectWasNotFound =
      typeof error === "object" &&
      error !== null &&
      "code" in error &&
      error.code === "UPLOAD_NOT_FOUND";
    if (hasHttpStatus(error) && !(result.timedOut && objectWasNotFound)) throw error;
    throw new Error(
      result.timedOut ? "上传等待超时，已停止推进，请重试。" : "上传未获确认，已停止推进，请重试。",
    );
  }
}
