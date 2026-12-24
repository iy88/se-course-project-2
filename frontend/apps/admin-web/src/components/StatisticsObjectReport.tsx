import type { ObjectDailyBucket, ObjectStatistics, StatisticsPeriod } from "../api";
import { useObjectStatistics } from "../hooks/use-admin-statistics";
import { groupedCountText, statisticsObjectTypeLabels } from "../labels";
import type { Selection } from "../statistics-object-selection";
import { statisticsFailure } from "../statistics-failure";
import { completeDailyBuckets } from "../statistics-time";
import { DailyTrendChart, type TrendSeries } from "./DailyTrendChart";
import { StatisticsFailureState } from "./StatisticsFailureState";
import { StatisticsMetric } from "./StatisticsMetric";
import { StatisticsWindowNote } from "./StatisticsWindowNote";
import { LoadingScreen } from "./StatusPanel";

function visitSeries(daily: readonly ObjectDailyBucket[]): TrendSeries[] {
  return [
    {
      key: "visits",
      label: "访问次数",
      tone: "course",
      values: daily.map((bucket) => bucket.visits),
    },
  ];
}

function ObjectMetrics({
  period,
  data,
  objectName,
}: {
  period: StatisticsPeriod;
  data: ObjectStatistics;
  objectName?: string;
}) {
  const typeLabel = statisticsObjectTypeLabels[data.objectType];
  const heading = objectName === undefined ? typeLabel : typeLabel + "：" + objectName;
  const daily = completeDailyBuckets(data.daily, data.from, data.to, (window) => ({
    ...window,
    visits: 0,
  }));
  return (
    <>
      <section className="panel statistics-panel">
        <h3>{heading}</h3>
        <dl className="summary-grid">
          <StatisticsMetric label="累计去重学生" value={groupedCountText(data.studentsTotal)} />
          <StatisticsMetric label="周期访问次数" value={groupedCountText(data.visitsInPeriod)} />
        </dl>
        <p className="panel-hint">累计人数不受周期影响；周期访问次数与人数不是同一刻度。</p>
      </section>
      <section className="panel statistics-panel">
        <h3>按{period === "24h" ? "小时" : "日"}访问次数</h3>
        <DailyTrendChart
          caption="按访问发生时间统计（北京时间）。"
          buckets={daily}
          series={visitSeries(daily)}
          emptyMessage="该周期没有访问记录。"
        />
      </section>
      <StatisticsWindowNote from={data.from} to={data.to} asOf={data.asOf} />
    </>
  );
}

export function StatisticsObjectReport({
  query,
  period,
  requestRevision,
  objectName,
}: {
  query: Selection;
  period: StatisticsPeriod;
  requestRevision: number;
  objectName?: string;
}) {
  const statistics = useObjectStatistics({ period, ...query }, requestRevision);
  if (statistics.isPending) {
    return <LoadingScreen label="正在加载对象统计…" />;
  }
  if (statistics.isError) {
    return (
      <StatisticsFailureState
        failure={statisticsFailure(statistics.error, "对象统计加载失败，请重试。")}
        onRetry={() => void statistics.refetch()}
      />
    );
  }
  return statistics.data === undefined ? null : (
    <ObjectMetrics period={period} data={statistics.data} objectName={objectName} />
  );
}
