import { useState } from "react";
import { ModelCallSection } from "../components/ModelCallSection";
import { ModelUsageFilterForm } from "../components/ModelUsageFilterForm";
import { ModelUsageSummarySection } from "../components/ModelUsageSummarySection";
import { useModelUsageFilters } from "../hooks/use-model-usage";
import type { FilterInput } from "../model-usage-window";

export function ModelUsagePage() {
  const filters = useModelUsageFilters();
  const [page, setPage] = useState(1);
  const [size, setSize] = useState(20);
  const [expanded, setExpanded] = useState<ReadonlySet<string>>(new Set());

  const resetTable = () => {
    setPage(1);
    setExpanded(new Set());
  };
  const apply = (values: FilterInput) => {
    if (filters.apply(values)) resetTable();
  };
  const clear = () => {
    filters.clear();
    resetTable();
  };
  const refresh = () => {
    filters.refresh();
    setExpanded(new Set());
  };
  const toggle = (callId: string) =>
    setExpanded((current) => {
      const next = new Set(current);
      if (next.has(callId)) {
        next.delete(callId);
      } else {
        next.add(callId);
      }
      return next;
    });

  return (
    <div className="page-stack">
      <section className="panel">
        <div className="panel-heading">
          <h2>模型用量</h2>
        </div>
        <p className="panel-hint">
          按时间窗、模型、用途和结果筛选。汇总覆盖整个时间窗，不随明细翻页改变。
        </p>
        <ModelUsageFilterForm
          applied={filters.applied}
          options={filters.options}
          formVersion={filters.formVersion}
          error={filters.windowError}
          onSubmit={apply}
          onClear={clear}
          onRefresh={refresh}
        />
        <ModelUsageSummarySection
          filters={filters.applied}
          requestRevision={filters.requestRevision}
        />
      </section>
      <section className="panel">
        <div className="panel-heading">
          <h3>调用明细</h3>
        </div>
        <ModelCallSection
          filters={filters.applied}
          page={page}
          size={size}
          requestRevision={filters.requestRevision}
          expanded={expanded}
          onToggle={toggle}
          onPage={setPage}
          onSize={(next) => {
            setSize(next);
            setPage(1);
          }}
        />
      </section>
    </div>
  );
}
