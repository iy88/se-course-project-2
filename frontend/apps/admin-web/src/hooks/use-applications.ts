import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import type { components } from "@project2/api-client";
import { api } from "../api";
import { protectedQueryKey } from "../identity";

export type ApplicationRecord = components["schemas"]["AdminTeacherApplicationView"];
export type ApplicationPage = components["schemas"]["AdminTeacherApplicationViewPage"];
export type ApplicationStatus = components["schemas"]["TeacherApplicationStatus"];

export type ApplicationFilters = {
  applicationStatus?: ApplicationStatus;
  page: number;
  size: number;
  sort?: string;
  requestRevision?: number;
};

export function submittedApplicationFilters(filters: ApplicationFilters) {
  return {
    ...(filters.applicationStatus ? { applicationStatus: filters.applicationStatus } : {}),
    page: filters.page,
    size: filters.size,
    ...(filters.sort ? { sort: filters.sort } : {}),
  };
}

export function applicationsQueryKey(filters: ApplicationFilters) {
  return protectedQueryKey(
    "teacher-applications",
    "list",
    filters.requestRevision
      ? { ...submittedApplicationFilters(filters), requestRevision: filters.requestRevision }
      : submittedApplicationFilters(filters),
  );
}

export function applicationQueryKey(applicationId: string) {
  return protectedQueryKey("teacher-applications", "detail", applicationId);
}

export function useApplications(filters: ApplicationFilters) {
  return useQuery({
    queryKey: applicationsQueryKey(filters),
    queryFn: () => api.adminAccounts.listApplications(submittedApplicationFilters(filters)),
    placeholderData: (previousData) => previousData,
    retry: false,
  });
}

export function useApplication(applicationId: string) {
  return useQuery({
    queryKey: applicationQueryKey(applicationId),
    queryFn: () => api.adminAccounts.applicationDetail(applicationId),
    retry: false,
  });
}

export type DecisionAction = "approve" | "reject";

type DecisionInput = {
  applicationId: string;
  action: DecisionAction;
  expectedRevision: number;
  reason?: string;
};

/**
 * Approving or rejecting changes both the application and the applicant account, so the list, the
 * detail and the account views are refreshed together after a confirmed decision.
 */
export function useTeacherDecision() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: ({ applicationId, action, expectedRevision, reason }: DecisionInput) =>
      action === "approve"
        ? api.adminAccounts.approveApplication(applicationId, { expectedRevision })
        : api.adminAccounts.rejectApplication(applicationId, {
            expectedRevision,
            reason: reason ?? "",
          }),
    onSuccess: (result) => {
      const { application } = result;
      queryClient.setQueryData(applicationQueryKey(application.applicationId), application);
      void queryClient.invalidateQueries({
        queryKey: protectedQueryKey("teacher-applications", "list"),
      });
      void queryClient.invalidateQueries({ queryKey: protectedQueryKey("accounts") });
    },
  });
}
