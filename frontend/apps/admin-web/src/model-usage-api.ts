import {
  api,
  type ModelCallPage,
  type ModelCallQuery,
  type ModelUsageFilters,
  type ModelUsageSummary,
} from "./api";

export type {
  ModelCallAttempt,
  ModelCallOutcome,
  ModelCallPage,
  ModelCallPurpose,
  ModelCallQuery,
  ModelDailyUsage,
  ModelUsageFilters,
  ModelUsageSummary,
} from "./api";
export { modelCallPurposeLabels } from "./labels";

export const modelUsage = {
  summary: (query: ModelUsageFilters & { includeDaily?: boolean }) =>
    api.request<ModelUsageSummary>("/admin/llm-calls/summary", { query }),
  calls: (query: ModelCallQuery) => api.request<ModelCallPage>("/admin/llm-calls", { query }),
};
