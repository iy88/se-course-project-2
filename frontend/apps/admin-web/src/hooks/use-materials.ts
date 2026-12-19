import { useQuery } from "@tanstack/react-query";
import type { MaterialManagementView, MaterialVersionStatus } from "@project2/api-client/material";
import { api } from "../api";
import { protectedQueryKey } from "../identity";

export type MaterialListFilters = {
  page: number;
  size: number;
  keyword?: string;
  versionStatus?: MaterialVersionStatus;
};

export const materialKeys = {
  all: protectedQueryKey("materials"),
  workbench: (filters: MaterialListFilters) => protectedQueryKey("materials", "workbench", filters),
  reviewQueue: (filters: MaterialListFilters) =>
    protectedQueryKey("materials", "review-queue", filters),
  management: (materialId: string) => protectedQueryKey("materials", "management", materialId),
};

/** The workbench only lists what the caller maintains, or everything for an administrator. */
export function useManagedMaterials(
  filters: MaterialListFilters,
  requestRevision = 0,
  enabled = true,
) {
  return useQuery({
    queryKey: [...materialKeys.workbench(filters), requestRevision],
    queryFn: () =>
      api.materials.listMyManagedMaterials(
        filters.page,
        filters.size,
        filters.keyword,
        filters.versionStatus,
      ),
    enabled,
    placeholderData: (previousData) => previousData,
    retry: false,
  });
}

/**
 * The review queue is the administrator view of candidate versions. The endpoint shares its page
 * projection with the workbench, so the pending status is the only filter it can rely on.
 */
export function useMaterialReviewQueue(filters: MaterialListFilters, requestRevision = 0) {
  return useQuery({
    queryKey: [...materialKeys.reviewQueue(filters), requestRevision],
    queryFn: () =>
      api.materials.listMaterialReviewQueue(
        filters.page,
        filters.size,
        filters.keyword,
        "PENDING_REVIEW",
      ),
    placeholderData: (previousData) => previousData,
    retry: false,
  });
}

/**
 * The management view is the only source of the maintainer, the versions and the open takedown
 * request; the workbench row cannot answer them.
 */
export function useMaterialManagement(materialId: string | undefined, enabled = true) {
  return useQuery<MaterialManagementView>({
    queryKey: materialKeys.management(materialId ?? ""),
    queryFn: () => api.materials.getMaterialManagement(materialId ?? ""),
    enabled: enabled && materialId !== undefined,
    retry: false,
  });
}
