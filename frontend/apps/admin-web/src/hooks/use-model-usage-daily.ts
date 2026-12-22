import { useQuery } from "@tanstack/react-query";
import { modelUsage, type ModelDailyUsage, type ModelUsageFilters } from "../model-usage-api";
import { protectedQueryKey } from "../identity";
import { submittedModelUsageFilters } from "./use-model-usage";

/** The daily series is a separate read so the summary and the detail table keep their own state. */
export function modelUsageDailyQueryKey(filters: ModelUsageFilters, requestRevision: number) {
  return protectedQueryKey(
    "model-usage",
    "daily",
    submittedModelUsageFilters(filters),
    requestRevision,
  );
}

export function useModelUsageDaily(
  filters: ModelUsageFilters,
  requestRevision: number,
  enabled = true,
) {
  return useQuery({
    queryKey: modelUsageDailyQueryKey(filters, requestRevision),
    queryFn: () =>
      modelUsage.summary({ ...submittedModelUsageFilters(filters), includeDaily: true }),
    enabled,
    retry: false,
  });
}

export type { ModelDailyUsage };
