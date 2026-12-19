import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import {
  type CourseMaintenanceAction,
  type CourseMaintenanceDisposition,
  type CourseMaintenanceItem,
  type CourseMaintenanceListQuery,
  type CourseMaintenanceStatus,
} from "@project2/api-client/maintenance";
import { api } from "../../api";
import { protectedQueryKey, type Identity } from "../../identity";
import { sessionIdentity, useSessionState } from "../../session";
import { courseAuthoringApi } from "../course-authoring/api";

export type MaintenanceQueueTab = {
  id: string;
  label: string;
  status: CourseMaintenanceStatus;
  disposition?: CourseMaintenanceDisposition;
};

export const teacherMaintenanceTabs: readonly MaintenanceQueueTab[] = [
  { id: "shared", label: "共享池", status: "OPEN", disposition: "SHARED_POOL" },
  { id: "assigned", label: "处理中", status: "OPEN", disposition: "ASSIGNED" },
  { id: "closed", label: "已办结", status: "CLOSED" },
];

export function useMaintenanceIdentity(): Identity | null {
  return sessionIdentity(useSessionState());
}

function fallbackKey(...parts: readonly unknown[]) {
  return ["protected", "anonymous", "maintenance", ...parts];
}

export function maintenanceListKey(identity: Identity | null, query: CourseMaintenanceListQuery) {
  return identity
    ? protectedQueryKey(identity, "maintenance", "list", query)
    : fallbackKey("list", query);
}

export function maintenanceDetailKey(identity: Identity | null, itemId: string) {
  return identity
    ? protectedQueryKey(identity, "maintenance", "detail", itemId)
    : fallbackKey("detail", itemId);
}

export function maintenanceHistoryKey(
  identity: Identity | null,
  itemId: string,
  page: number,
  size: number,
) {
  return identity
    ? protectedQueryKey(identity, "maintenance", "history", itemId, page, size)
    : fallbackKey("history", itemId, page, size);
}

export function useMaintenanceList(identity: Identity | null, query: CourseMaintenanceListQuery) {
  return useQuery({
    queryKey: maintenanceListKey(identity, query),
    queryFn: () => api.maintenance.list(query),
    enabled: identity !== null,
    retry: false,
    placeholderData: (previous) => previous,
  });
}

export function useMaintenanceItem(identity: Identity | null, itemId: string) {
  return useQuery({
    queryKey: maintenanceDetailKey(identity, itemId),
    queryFn: () => api.maintenance.detail(itemId),
    enabled: identity !== null,
    retry: false,
  });
}

export function useMaintenanceHistory(
  identity: Identity | null,
  itemId: string,
  page: number,
  size: number,
) {
  return useQuery({
    queryKey: maintenanceHistoryKey(identity, itemId, page, size),
    queryFn: () => api.maintenance.history(itemId, { page, size }),
    enabled: identity !== null,
    retry: false,
  });
}

function isConflict(failure: unknown): boolean {
  return (
    typeof failure === "object" &&
    failure !== null &&
    "status" in failure &&
    (failure.status === 409 || failure.status === 404)
  );
}

export function useMaintenanceAction(identity: Identity | null) {
  const queryClient = useQueryClient();
  const root = identity
    ? protectedQueryKey(identity, "maintenance")
    : ["protected", "anonymous", "maintenance"];
  return useMutation({
    mutationFn: ({
      itemId,
      body,
      idempotencyKey,
    }: {
      itemId: string;
      body: CourseMaintenanceAction;
      idempotencyKey: string;
    }) => api.maintenance.act(itemId, body, idempotencyKey),
    onSuccess: (updated: CourseMaintenanceItem) => {
      if (identity) {
        queryClient.setQueryData(maintenanceDetailKey(identity, updated.itemId), updated);
        void queryClient.invalidateQueries({
          queryKey: protectedQueryKey(identity, "maintenance", "list"),
        });
        void queryClient.invalidateQueries({
          queryKey: protectedQueryKey(identity, "maintenance", "history", updated.itemId),
        });
      }
    },
    onError: (failure) => {
      if (isConflict(failure)) {
        void queryClient.invalidateQueries({ queryKey: root });
      }
    },
  });
}

export function useMaintenanceTargets(
  identity: Identity | null,
  item: CourseMaintenanceItem | undefined,
) {
  const allowed = item?.allowedActions ?? [];
  const needsTeachers = Boolean(item && allowed.includes("ASSIGN_FALLBACK"));
  const needsMaintainers = Boolean(item && allowed.includes("REQUEST_TRANSFER"));
  const teachers = useQuery({
    queryKey: identity
      ? protectedQueryKey(identity, "maintenance", "eligible-teachers")
      : fallbackKey("eligible-teachers"),
    queryFn: () =>
      api.adminAccounts.list({
        page: 1,
        size: 100,
        role: "TEACHER",
        teacherQualificationStatus: "APPROVED",
        accountStatus: "ENABLED",
      }),
    enabled: identity !== null && needsTeachers,
    retry: false,
  });
  const maintainers = useQuery({
    queryKey: identity
      ? protectedQueryKey(identity, "maintenance", "maintainers", item?.courseId ?? "none")
      : fallbackKey("maintainers", item?.courseId ?? "none"),
    queryFn: () => courseAuthoringApi.getDraft(item?.courseId ?? ""),
    enabled: identity !== null && needsMaintainers && Boolean(item?.courseId),
    retry: false,
  });
  return {
    teachers: (teachers.data?.items ?? []).map((entry) => ({
      accountId: entry.accountId,
      displayName: entry.displayName,
    })),
    teachersLoading: needsTeachers && teachers.isPending,
    teachersError: teachers.isError,
    teachersRetry: () => void teachers.refetch(),
    maintainers: (maintainers.data?.maintainers ?? []).map((entry) => ({
      accountId: entry.accountId,
      displayName: entry.displayName,
    })),
    maintainersLoading: needsMaintainers && maintainers.isPending,
    maintainersError: maintainers.isError,
    maintainersRetry: () => void maintainers.refetch(),
  };
}
