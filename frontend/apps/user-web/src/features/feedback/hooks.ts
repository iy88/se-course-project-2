import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import type { FeedbackDisputeRequest, FeedbackStage } from "./api";
import { userFeedbackApi } from "./api";
import { protectedQueryKey, type Identity } from "../../identity";
import { sessionIdentity, useSessionState } from "../../session";

export function useFeedbackIdentity(): Identity | null {
  return sessionIdentity(useSessionState());
}

export function feedbackKey(identity: Identity | null, ...parts: readonly unknown[]) {
  return identity
    ? protectedQueryKey(identity, "feedback", ...parts)
    : ["protected", "anonymous", "feedback", ...parts];
}

export function useMyFeedbackList(
  identity: Identity | null,
  query: { stage?: FeedbackStage; page: number; size: number },
) {
  return useQuery({
    queryKey: feedbackKey(identity, "list", query),
    queryFn: () => userFeedbackApi.list(query),
    enabled: identity !== null,
    retry: false,
    placeholderData: (previous) => previous,
  });
}

export function useFeedbackDetail(identity: Identity | null, feedbackId: string) {
  return useQuery({
    queryKey: feedbackKey(identity, "detail", feedbackId),
    queryFn: () => userFeedbackApi.detail(feedbackId),
    enabled: identity !== null,
    retry: false,
  });
}

export function useFeedbackDispute(identity: Identity | null) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: ({
      feedbackId,
      body,
      idempotencyKey,
    }: {
      feedbackId: string;
      body: FeedbackDisputeRequest;
      idempotencyKey: string;
    }) => userFeedbackApi.dispute(feedbackId, body, idempotencyKey),
    onSuccess: () => {
      if (identity) {
        void queryClient.invalidateQueries({ queryKey: protectedQueryKey(identity, "feedback") });
      }
    },
  });
}
