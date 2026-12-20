import {
  api,
  type ModelCallAttempt as Attempt,
  type ModelCallPage as Page,
  type ModelUsageSummary as Summary,
  type ModelUsageFilters as Filters,
  type ModelCallPurpose as Purpose,
} from "./api";
import { modelCallPurposeLabels as existingLabels } from "./labels";

export type { ModelCallOutcome } from "./api";
const qaLabels = {
  QA_PLAN: "问答规划",
  QA_QUERY: "问答检索",
  QA_RERANK: "问答重排",
  QA_GENERATION: "回答生成",
};
export const modelCallPurposeLabels = { ...existingLabels, ...qaLabels };
export type ModelCallPurpose = Purpose | keyof typeof qaLabels;
export type ModelUsageFilters = Omit<Filters, "purpose"> & { purpose?: ModelCallPurpose };
export type ModelCallQuery = ModelUsageFilters & { page: number; size: number };
export type ModelCallAttempt = Omit<Attempt, "purpose"> & {
  purpose: ModelCallPurpose;
  sentAt: string | null;
  endedAt: string | null;
  cacheHitInputTokens: number | null;
};
export type ModelCallPage = Omit<Page, "items"> & { items: ModelCallAttempt[] };
type UsageTotals = { cacheHitInputTokens: number; authorizedUnsentCount: number };
export type ModelDailyUsage = NonNullable<Summary["daily"]>[number] & UsageTotals;
export type ModelUsageSummary = Omit<Summary, "byModel" | "daily"> &
  UsageTotals & {
    byModel: (Summary["byModel"][number] & UsageTotals)[];
    daily?: ModelDailyUsage[];
  };
export const modelUsage = {
  summary: (query: ModelUsageFilters & { includeDaily?: boolean }) =>
    api.request<ModelUsageSummary>("/admin/llm-calls/summary", { query }),
  calls: (query: ModelCallQuery) => api.request<ModelCallPage>("/admin/llm-calls", { query }),
};
