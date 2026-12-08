import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import type { components } from "@project2/api-client";
import { api } from "../api";
import { protectedQueryKey } from "../identity";

export type AccountRecord = components["schemas"]["AdminAccountView"];
export type AccountPage = components["schemas"]["AdminAccountViewPage"];
export type AccountRole = components["schemas"]["AccountRole"];
export type AccountStatus = components["schemas"]["AccountStatus"];
export type TeacherQualificationStatus = components["schemas"]["TeacherQualificationStatus"];

export type AccountFilters = {
  query?: string;
  role?: AccountRole;
  teacherQualificationStatus?: TeacherQualificationStatus;
  accountStatus?: AccountStatus;
  page: number;
  size: number;
  sort?: string;
  requestRevision?: number;
};

/** Drops blank fields so the request carries only the filters the operator selected. */
export function submittedFilters(filters: AccountFilters) {
  return {
    ...(filters.query ? { query: filters.query } : {}),
    ...(filters.role ? { role: filters.role } : {}),
    ...(filters.teacherQualificationStatus
      ? { teacherQualificationStatus: filters.teacherQualificationStatus }
      : {}),
    ...(filters.accountStatus ? { accountStatus: filters.accountStatus } : {}),
    page: filters.page,
    size: filters.size,
    ...(filters.sort ? { sort: filters.sort } : {}),
  };
}

export function accountsQueryKey(filters: AccountFilters) {
  return protectedQueryKey(
    "accounts",
    "list",
    filters.requestRevision
      ? { ...submittedFilters(filters), requestRevision: filters.requestRevision }
      : submittedFilters(filters),
  );
}

export function accountQueryKey(accountId: string) {
  return protectedQueryKey("accounts", "detail", accountId);
}

export function useAccounts(filters: AccountFilters) {
  return useQuery({
    queryKey: accountsQueryKey(filters),
    queryFn: () => api.adminAccounts.list(submittedFilters(filters)),
    placeholderData: (previousData) => previousData,
    retry: false,
  });
}

export function useAccount(accountId: string) {
  return useQuery({
    queryKey: accountQueryKey(accountId),
    queryFn: () => api.adminAccounts.detail(accountId),
    retry: false,
  });
}

export type AccountStatusAction = "enable" | "disable";

type StatusChangeInput = {
  accountId: string;
  action: AccountStatusAction;
  expectedRevision: number;
  reason?: string;
};

/**
 * Sends the operator's revision so the server can refuse a stale page instead of overwriting a
 * newer decision. A refused change leaves the cached detail untouched for the caller to refresh.
 */
export function useAccountStatusChange() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: ({ accountId, action, expectedRevision, reason }: StatusChangeInput) => {
      const body = { expectedRevision, ...(reason ? { reason } : {}) };
      return action === "disable"
        ? api.adminAccounts.disable(accountId, body)
        : api.adminAccounts.enable(accountId, body);
    },
    onSuccess: (account) => {
      queryClient.setQueryData(accountQueryKey(account.accountId), account);
      void queryClient.invalidateQueries({ queryKey: protectedQueryKey("accounts", "list") });
    },
  });
}
