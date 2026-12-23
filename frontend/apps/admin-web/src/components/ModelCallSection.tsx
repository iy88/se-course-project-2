import type { ModelUsageFilters } from "../model-usage-api";
import { useModelCalls } from "../hooks/use-model-usage";
import { apiStatusMessage } from "../messages";
import { pageSizes } from "../search";
import { ModelCallTable } from "./ModelCallTable";
import { EmptyState, LoadingScreen } from "./StatusPanel";

/** ST-07 page of attempts for the applied filters and the current page window. */
export function ModelCallSection({
  filters,
  page,
  size,
  requestRevision,
  expanded,
  onToggle,
  onPage,
  onSize,
}: {
  filters: ModelUsageFilters;
  page: number;
  size: number;
  requestRevision: number;
  expanded: ReadonlySet<string>;
  onToggle: (callId: string) => void;
  onPage: (next: number) => void;
  onSize: (next: number) => void;
}) {
  const calls = useModelCalls({ ...filters, page, size }, requestRevision);
  if (calls.isPending) {
    return <LoadingScreen label="正在加载调用明细…" />;
  }
  if (calls.isError) {
    return (
      <div className="notice notice-error" role="alert">
        {apiStatusMessage(calls.error, "调用明细加载失败，请重试。")}
        <button type="button" className="link-button" onClick={() => void calls.refetch()}>
          重试
        </button>
      </div>
    );
  }
  if (!calls.data) {
    return null;
  }
  if (calls.data.items.length === 0) {
    return <EmptyState>没有符合条件的调用明细。</EmptyState>;
  }
  return (
    <ModelCallTable
      page={calls.data}
      expanded={expanded}
      onToggle={onToggle}
      onPage={onPage}
      onSize={onSize}
      sizes={pageSizes}
    />
  );
}
