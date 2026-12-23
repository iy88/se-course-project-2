import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import {
  api,
  type FeedbackAssignmentRequest,
  type FeedbackConclusionRequest,
  type FeedbackInboxQuery,
} from "../api";
import { protectedQueryKey } from "../identity";

export function submittedFeedbackFilters(query: FeedbackInboxQuery) {
  return {
    ...(query.stage ? { stage: query.stage } : {}),
    page: query.page,
    size: query.size,
  };
}

export function feedbackInboxQueryKey(query: FeedbackInboxQuery, requestRevision: number) {
  return protectedQueryKey("feedback", "inbox", submittedFeedbackFilters(query), requestRevision);
}

export function feedbackDetailQueryKey(feedbackId: string) {
  return protectedQueryKey("feedback", "detail", feedbackId);
}

export function useFeedbackInbox(query: FeedbackInboxQuery, requestRevision: number) {
  return useQuery({
    queryKey: feedbackInboxQueryKey(query, requestRevision),
    queryFn: () => api.adminFeedback.inbox(submittedFeedbackFilters(query)),
    placeholderData: (previousData) => previousData,
    retry: false,
  });
}

export function useFeedbackDetail(feedbackId: string) {
  return useQuery({
    queryKey: feedbackDetailQueryKey(feedbackId),
    queryFn: () => api.adminFeedback.detail(feedbackId),
    gcTime: 0,
    staleTime: 0,
    refetchOnWindowFocus: true,
    retry: false,
  });
}

/** A confirmed handling action changes the row and its history, so list and detail refresh together. */
function useFeedbackAction<Input>(mutate: (input: Input) => Promise<unknown>) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: mutate,
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: protectedQueryKey("feedback") });
    },
  });
}

export function useAssignmentCandidates(feedbackId: string, enabled: boolean) {
  return useQuery({
    queryKey: protectedQueryKey("feedback", "assignment-candidates", feedbackId),
    queryFn: () => api.adminFeedback.assignmentCandidates(feedbackId),
    enabled,
    retry: false,
    gcTime: 0,
    staleTime: 0,
  });
}

export function useFeedbackAssignment() {
  return useFeedbackAction(
    ({
      feedbackId,
      body,
      idempotencyKey,
    }: {
      feedbackId: string;
      body: FeedbackAssignmentRequest;
      idempotencyKey: string;
    }) => api.adminFeedback.assign(feedbackId, body, idempotencyKey),
  );
}

export function useFeedbackAcceptance() {
  return useFeedbackAction(
    ({ feedbackId, expectedRevision }: { feedbackId: string; expectedRevision: number }) =>
      api.adminFeedback.accept(feedbackId, expectedRevision),
  );
}

export function useFeedbackConclusion() {
  return useFeedbackAction(
    ({ feedbackId, body }: { feedbackId: string; body: FeedbackConclusionRequest }) =>
      api.adminFeedback.conclude(feedbackId, body),
  );
}
