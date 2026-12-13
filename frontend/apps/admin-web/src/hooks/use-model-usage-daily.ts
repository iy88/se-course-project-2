import { useQuery } from "@tanstack/react-query";
import { api, type ModelDailyUsage, type ModelUsageFilters } from "../api";
import { protectedQueryKey } from "../identity";
import { submittedModelUsageFilters } from "./use-model-usage";

/** The daily series is a separate read so the summary and the detail table keep their own state. */
export function modelUsageDailyQueryKey(filters: ModelUsageFilters, requestRevision: number) {
  return protectedQueryKey("model-usage", "daily", filters.from, filters.to, requestRevision);
}

export function useModelUsageDaily(filters: ModelUsageFilters, requestRevision: number) {
  return useQuery({
    queryKey: modelUsageDailyQueryKey(filters, requestRevision),
    queryFn: () =>
      api.adminModelUsage.summary({ ...submittedModelUsageFilters(filters), includeDaily: true }),
    retry: false,
  });
}

export type { ModelDailyUsage };
