import type { components, FeedbackDetail } from "@project2/api-client";
import { api } from "../../api";

type Schemas = components["schemas"];

export type FeedbackListItem = Schemas["FeedbackListItem"];
type FeedbackUserPage = Schemas["FeedbackUserPage"];
export type { FeedbackDetail, FeedbackDispute } from "@project2/api-client";
export type FeedbackDisputeRequest = Schemas["FeedbackDisputeRequest"];
type FeedbackDisputed = Schemas["FeedbackDisputed"];
export type FeedbackStage = FeedbackListItem["stage"];

const uuidPattern = /^[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}$/iu;

export function isFeedbackUuid(value: string): boolean {
  return uuidPattern.test(value);
}

function resourceId(value: string): string {
  if (!uuidPattern.test(value)) throw new TypeError("Expected a UUID resource identifier.");
  return encodeURIComponent(value);
}

const detailPath = (feedbackId: string) => `/feedbacks/${resourceId(feedbackId)}`;

export type InboxStage = Schemas["FeedbackInboxItem"]["stage"];
export type HandlingAction =
  | { action: "accept" }
  | { action: "request_transfer"; reason: string }
  | { action: "conclude"; result: string; basis: string; needRevision: boolean };

export const userFeedbackApi = {
  inbox: (query: { page: number; size: number; stage?: InboxStage }) =>
    api.request<Schemas["FeedbackInboxPage"]>("/feedback-inbox", { query }),
  handle: async (feedbackId: string, expectedRevision: number, command: HandlingAction) => {
    const path = detailPath(feedbackId);
    if (command.action === "accept") {
      await api.request<Schemas["FeedbackAccepted"]>(path + "/acceptance", {
        method: "POST",
        query: { expectedRevision },
      });
    } else if (command.action === "request_transfer") {
      await api.request<Schemas["FeedbackAssignmentResult"]>(path + "/assignment", {
        method: "POST",
        body: { ...command, expectedRevision } satisfies Schemas["FeedbackAssignmentRequest"],
      });
    } else {
      const { result, basis, needRevision } = command;
      await api.request<Schemas["FeedbackConcluded"]>(path + "/conclusions", {
        method: "POST",
        body: {
          result,
          basis,
          needRevision,
          expectedRevision,
        } satisfies Schemas["FeedbackConclusionRequest"],
      });
    }
  },
  list: (query: { stage?: FeedbackStage; page: number; size: number }) =>
    api.request<FeedbackUserPage>("/feedbacks", { query }),
  detail: (feedbackId: string) => api.request<FeedbackDetail>(detailPath(feedbackId)),
  dispute: (feedbackId: string, body: FeedbackDisputeRequest, idempotencyKey?: string) =>
    api.request<FeedbackDisputed>(`${detailPath(feedbackId)}/disputes`, {
      method: "POST",
      body,
      ...(idempotencyKey === undefined ? {} : { headers: { "Idempotency-Key": idempotencyKey } }),
    }),
};
