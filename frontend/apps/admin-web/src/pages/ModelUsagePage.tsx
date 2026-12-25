import { StatisticsPeriodPicker } from "../components/StatisticsPeriodPicker";
import { useState } from "react";
import type { ModelUsageFilters } from "../model-usage-api";
import { DailyTrendChart, type TrendSeries } from "../components/DailyTrendChart";
import { ModelCallSection } from "../components/ModelCallSection";
import { ModelUsageFilterForm } from "../components/ModelUsageFilterForm";
import { ModelUsageSummarySection } from "../components/ModelUsageSummarySection";
import { StatisticsFailureState } from "../components/StatisticsFailureState";
import { LoadingScreen } from "../components/StatusPanel";
import { useModelUsageDaily } from "../hooks/use-model-usage-daily";
import { useModelUsageFilters } from "../hooks/use-model-usage";
import type { FilterInput } from "../model-usage-window";
import { statisticsFailure } from "../statistics-failure";
import { chartWindowDays, completeDailyBuckets } from "../statistics-time";

/** Daily calls and token outcomes: the chart reads its own buckets and never spreads the totals. */
function ModelUsageDailySection({
  filters,
  requestRevision,
}: {
  filters: ModelUsageFilters;
  requestRevision: number;
}) {
  const widthDays = (Date.parse(filters.to) - Date.parse(filters.from)) / 86_400_000;
  const daily = useModelUsageDaily(filters, requestRevision, widthDays <= chartWindowDays);
  if (widthDays > chartWindowDays) {
    return (
      <section className="panel">
        <div className="panel-heading">
          <h3>按日趋势</h3>
        </div>
        <p className="panel-hint">日趋势最多查看 31 天，请缩短时间窗后再查看。</p>
      </section>
    );
  }
  const buckets =
    daily.data === undefined
      ? []
      : completeDailyBuckets(daily.data.daily ?? [], filters.from, filters.to, (window) => ({
          ...window,
          prepared: 0,
          calls: 0,
          succeeded: 0,
          failed: 0,
          unknown: 0,
          retried: 0,
          tokensIn: null,
          tokensOut: null,
          totalTokens: null,
          unknownUsage: 0,
          cacheHitInputTokens: null,
          authorizedUnsentCount: 0,
        }));
  const series: TrendSeries[] = [
    {
      key: "calls",
      label: "已发送",
      tone: "course",
      values: buckets.map((bucket) => bucket.calls),
    },
    {
      key: "succeeded",
      label: "成功",
      tone: "section",
      values: buckets.map((bucket) => bucket.succeeded),
    },
    {
      key: "failed",
      label: "失败",
      tone: "material",
      values: buckets.map((bucket) => bucket.failed),
    },
    {
      key: "unknown",
      label: "结果不明",
      tone: "pending",
      values: buckets.map((bucket) => bucket.unknown),
    },
  ];
  return (
    <section className="panel">
      <div className="panel-heading">
        <h3>{widthDays === 1 ? "按小时趋势" : "按日趋势"}</h3>
      </div>
      {daily.isPending ? <LoadingScreen label="正在加载调用趋势…" /> : null}
      {daily.isError ? (
        <StatisticsFailureState
          failure={statisticsFailure(daily.error, "调用趋势加载失败，请重试。")}
          onRetry={() => void daily.refetch()}
        />
      ) : null}
      {daily.data === undefined || daily.isError ? null : (
        <DailyTrendChart
          caption="按模型调用起始时间统计（北京时间）。未出站请求不计入已发送。"
          description="没有调用的时段显示为 0，结果不明的调用单独统计。"
          buckets={buckets}
          series={series}
          emptyMessage="该时间窗没有调用记录。"
        />
      )}
    </section>
  );
}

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
        <p className="panel-hint">
          按时间窗、模型、用途和结果筛选。汇总覆盖整个时间窗，不随明细翻页改变。
        </p>
        <StatisticsPeriodPicker
          period={filters.period}
          onChange={(period) => {
            filters.selectPeriod(period);
            resetTable();
          }}
        />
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
      <ModelUsageDailySection filters={filters.applied} requestRevision={filters.requestRevision} />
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
