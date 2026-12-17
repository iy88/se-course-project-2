import type { components } from "@project2/api-client";
import { api } from "../../api";

type Schemas = components["schemas"];

export type FeedbackListItem = Schemas["FeedbackListItem"];
export type FeedbackUserPage = Schemas["FeedbackUserPage"];
export type FeedbackDetail = Schemas["FeedbackDetail"];
export type FeedbackDisputeRequest = Schemas["FeedbackDisputeRequest"];
export type FeedbackDisputed = Schemas["FeedbackDisputed"];
export type FeedbackStage = FeedbackListItem["stage"];
export type FeedbackTargetType = FeedbackListItem["targetType"];

const uuidPattern = /^[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}$/iu;

export function isFeedbackUuid(value: string): boolean {
  return uuidPattern.test(value);
}

function resourceId(value: string): string {
  if (!uuidPattern.test(value)) throw new TypeError("Expected a UUID resource identifier.");
  return encodeURIComponent(value);
}

const detailPath = (feedbackId: string) => `/feedbacks/${resourceId(feedbackId)}`;

export const userFeedbackApi = {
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
