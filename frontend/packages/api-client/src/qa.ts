import type { Options } from "./index";
import type { components } from "@project2/contracts";

type Schemas = components["schemas"];
type QaRequest = <T>(path: string, options?: Options) => Promise<T>;

export type QaCreateSessionBody = Schemas["QaCreateSessionRequest"];
export type QaGenerationRequestBody = Schemas["GenerationRequest"];
export type QaGenerationAccepted = Schemas["GenerationAccepted"];
export type QaSessionSnapshot = Schemas["SessionSnapshot"];
export type QaGenerationOptionsRequest = Schemas["QaGenerationOptionsRequest"];
export type QaGenerationOptionsView = Schemas["QaGenerationOptionsView"];
export type QaGenerationCapabilities = Schemas["QaGenerationCapabilities"];
export type QaAttachmentUploadBody = Schemas["QaAttachmentUploadRequest"];
export type QaAttachmentUploadTicket = Schemas["QaAttachmentUploadTicket"];
export type QaAttachmentView = Schemas["AttachmentView"];

const uuid = /^[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}$/iu;

function resourceId(value: string): string {
  if (!uuid.test(value)) throw new TypeError("Expected a UUID resource identifier.");
  return encodeURIComponent(value);
}

/** QA-01/QA-02/QA-05 transport methods; writes rely on the shared cookie CSRF mode. */
export function qaMethods(request: QaRequest) {
  return {
    createSession: (body: QaCreateSessionBody, signal?: AbortSignal) =>
      request<QaSessionSnapshot>("/qa/sessions", { method: "POST", body, signal }),
    getSession: (sessionId: string, answerVersionId?: string, signal?: AbortSignal) =>
      request<QaSessionSnapshot>(`/qa/sessions/${resourceId(sessionId)}`, {
        query: answerVersionId === undefined ? undefined : { answerVersionId },
        signal,
      }),
    acceptGeneration: (sessionId: string, body: QaGenerationRequestBody, signal?: AbortSignal) =>
      request<QaGenerationAccepted>(`/qa/sessions/${resourceId(sessionId)}/generations`, {
        method: "POST",
        body,
        signal,
      }),
    beginAttachmentUpload: (
      sessionId: string,
      body: QaAttachmentUploadBody,
      signal?: AbortSignal,
    ) =>
      request<QaAttachmentUploadTicket>(
        `/qa/sessions/${resourceId(sessionId)}/attachments/uploads`,
        { method: "POST", body, signal },
      ),
    confirmAttachmentUpload: (sessionId: string, uploadId: string, signal?: AbortSignal) =>
      request<QaAttachmentView>(
        `/qa/sessions/${resourceId(sessionId)}/attachments/uploads/${resourceId(uploadId)}/confirm`,
        { method: "POST", signal },
      ),
  };
}
