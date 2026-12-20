import type { ModelUsageFilters } from "../model-usage-api";
import { useModelUsageSummary } from "../hooks/use-model-usage";
import { apiStatusMessage } from "../messages";
import { ModelUsageSummaryPanel } from "./ModelUsageSummary";
import { LoadingScreen } from "./StatusPanel";

/** ST-06 summary for the applied filters; it is read separately from the attempts page. */
export function ModelUsageSummarySection({
  filters,
  requestRevision,
}: {
  filters: ModelUsageFilters;
  requestRevision: number;
}) {
  const summary = useModelUsageSummary(filters, requestRevision);
  if (summary.isPending) {
    return <LoadingScreen label="正在加载汇总…" />;
  }
  if (summary.isError) {
    return (
      <div className="notice notice-error" role="alert">
        {apiStatusMessage(summary.error, "模型用量汇总加载失败，请重试。")}
        <button type="button" className="link-button" onClick={() => void summary.refetch()}>
          重试
        </button>
      </div>
    );
  }
  return summary.data ? <ModelUsageSummaryPanel summary={summary.data} /> : null;
}
