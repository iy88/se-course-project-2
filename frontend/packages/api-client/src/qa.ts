import type { Options } from "./index";
import type { components } from "@project2/contracts";
import { UPLOAD_CONFIRM_TIMEOUT_MS } from "@project2/api-client/object-upload";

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
export type QaSessionPage = Schemas["QaSessionPage"];
export type QaActivateAnswerRequest = Schemas["QaActivateAnswerRequest"];
export type QaSseEvent = Schemas["QaSseEvent"];
export type QaSseSourcesData = Schemas["QaSseSourcesData"];
export type QaSseDeltaData = Schemas["QaSseDeltaData"];
export type QaSseDeltaChannel = Schemas["QaSseDeltaChannel"];
export type QaSseCompletedData = Schemas["QaSseCompletedData"];
export type QaSseFailedData = Schemas["QaSseFailedData"];
export type QaReadOnlyEvidence = Schemas["ReadOnlyEvidence"];

const uuid = /^[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}$/iu;
const decimal = /^(0|[1-9][0-9]*)$/u;

function resourceId(value: string): string {
  if (!uuid.test(value)) throw new TypeError("Expected a UUID resource identifier.");
  return encodeURIComponent(value);
}

function revision(value: string): string {
  if (!decimal.test(value)) throw new TypeError("Expected a decimal revision string.");
  return value;
}

/** QA-01/QA-02/QA-05 transport methods; writes rely on the shared cookie CSRF mode. */
export function qaMethods(request: QaRequest) {
  return {
    getCapabilities: (signal?: AbortSignal) =>
      request<Schemas["QaCapabilities"]>("/qa/capabilities", { signal }),
    listSessions: (query?: { page?: number; size?: number }, signal?: AbortSignal) =>
      request<QaSessionPage>("/qa/sessions", { query, signal }),
    createSession: (body: QaCreateSessionBody, signal?: AbortSignal) =>
      request<QaSessionSnapshot>("/qa/sessions", { method: "POST", body, signal }),
    getSession: (sessionId: string, answerVersionId?: string, signal?: AbortSignal) =>
      request<QaSessionSnapshot>(`/qa/sessions/${resourceId(sessionId)}`, {
        query:
          answerVersionId === undefined
            ? undefined
            : { answerVersionId: resourceId(answerVersionId) },
        signal,
      }),
    deleteSession: (sessionId: string, signal?: AbortSignal) =>
      request<void>(`/qa/sessions/${resourceId(sessionId)}`, { method: "DELETE", signal }),
    activateAnswer: (sessionId: string, body: QaActivateAnswerRequest, signal?: AbortSignal) =>
      request<QaSessionSnapshot>(`/qa/sessions/${resourceId(sessionId)}/active-answer`, {
        method: "PUT",
        body,
        signal,
      }),
    acceptGeneration: (sessionId: string, body: QaGenerationRequestBody, signal?: AbortSignal) =>
      request<QaGenerationAccepted>(`/qa/sessions/${resourceId(sessionId)}/generations`, {
        method: "POST",
        body,
        signal,
      }),
    deleteUserMessage: (
      sessionId: string,
      messageId: string,
      expectedHistoryRevision: string,
      signal?: AbortSignal,
    ) =>
      request<QaSessionSnapshot>(
        `/qa/sessions/${resourceId(sessionId)}/messages/${resourceId(messageId)}`,
        {
          method: "DELETE",
          query: { expectedHistoryRevision: revision(expectedHistoryRevision) },
          signal,
        },
      ),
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
        { method: "POST", signal, timeout: UPLOAD_CONFIRM_TIMEOUT_MS },
      ),
  };
}
