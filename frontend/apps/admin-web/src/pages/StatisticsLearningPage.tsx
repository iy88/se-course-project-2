import { useState } from "react";
import type { LearningDailyBucket, StatisticsPeriod } from "../api";
import { DailyTrendChart, type TrendSeries } from "../components/DailyTrendChart";
import { StatisticsFailureState } from "../components/StatisticsFailureState";
import { StatisticsLayout } from "../components/StatisticsLayout";
import { StatisticsMetric } from "../components/StatisticsMetric";
import { StatisticsPeriodPicker } from "../components/StatisticsPeriodPicker";
import { StatisticsWindowNote } from "../components/StatisticsWindowNote";
import { LoadingScreen } from "../components/StatusPanel";
import { useLearningStatistics } from "../hooks/use-admin-statistics";
import { groupedCountText } from "../labels";
import { statisticsFailure } from "../statistics-failure";

function visitSeries(daily: readonly LearningDailyBucket[]): TrendSeries[] {
  return [
    {
      key: "courseVisits",
      label: "课程访问",
      tone: "course",
      values: daily.map((bucket) => bucket.courseVisits),
    },
    {
      key: "sectionVisits",
      label: "节访问",
      tone: "section",
      values: daily.map((bucket) => bucket.sectionVisits),
    },
    {
      key: "materialVisits",
      label: "资料访问",
      tone: "material",
      values: daily.map((bucket) => bucket.materialVisits),
    },
  ];
}

function studentSeries(daily: readonly LearningDailyBucket[]): TrendSeries[] {
  return [
    {
      key: "activeStudents",
      label: "活跃学生",
      tone: "students",
      values: daily.map((bucket) => bucket.activeStudents),
    },
  ];
}

/**
 * Learning statistics. Visits and people are two different measures, so they never share an axis:
 * the three visit kinds are drawn together, and active students get their own block and their own
 * chart because daily counts cannot be added up to the period count.
 */
export function StatisticsLearningPage() {
  const [period, setPeriod] = useState<StatisticsPeriod>("7d");
  const [requestRevision, setRequestRevision] = useState(0);
  const learning = useLearningStatistics(period, requestRevision);
  const data = learning.data;

  return (
    <StatisticsLayout
      current="/statistics/learning"
      title="学习统计"
      description="课程、节、资料的周期访问与每日趋势。"
    >
      <StatisticsPeriodPicker
        period={period}
        onChange={setPeriod}
        onRefresh={() => setRequestRevision((revision) => revision + 1)}
      />
      {learning.isPending ? <LoadingScreen label="正在加载学习统计…" /> : null}
      {learning.isError ? (
        <StatisticsFailureState
          failure={statisticsFailure(learning.error, "学习统计加载失败，请重试。")}
          onRetry={() => void learning.refetch()}
        />
      ) : null}
      {data === undefined ? null : (
        <>
          <section className="panel statistics-panel" aria-labelledby="learning-students-heading">
            <h3 id="learning-students-heading">活跃学生</h3>
            <p className="statistics-figure">{groupedCountText(data.activeStudents)}</p>
            <p className="panel-hint">
              周期内去重的学生人数。人数与访问次数不是同一刻度，不能相加，也不能用日人数累加。
            </p>
          </section>
          <section className="panel statistics-panel" aria-labelledby="learning-visits-heading">
            <h3 id="learning-visits-heading">周期访问次数</h3>
            <dl className="summary-grid">
              <StatisticsMetric label="课程访问" value={groupedCountText(data.courseVisits)} />
              <StatisticsMetric label="节访问" value={groupedCountText(data.sectionVisits)} />
              <StatisticsMetric label="资料访问" value={groupedCountText(data.materialVisits)} />
            </dl>
            <p className="panel-hint">
              次数按访问发生时间归入周期；资料访问不倒算父课程或节的次数。
            </p>
          </section>
          <section className="panel statistics-panel" aria-labelledby="learning-trend-heading">
            <h3 id="learning-trend-heading">按日访问趋势</h3>
            <DailyTrendChart
              caption="课程、节、资料每日访问次数（UTC）"
              buckets={data.daily}
              series={visitSeries(data.daily)}
              emptyMessage="该周期没有每日访问数据。"
            />
          </section>
          <section
            className="panel statistics-panel"
            aria-labelledby="learning-daily-students-heading"
          >
            <h3 id="learning-daily-students-heading">每日活跃学生</h3>
            <DailyTrendChart
              caption="每日活跃学生人数（UTC）"
              description="单独成图：人数与访问次数不是同一刻度，也不相加。"
              buckets={data.daily}
              series={studentSeries(data.daily)}
              emptyMessage="该周期没有每日活跃学生数据。"
            />
          </section>
          <StatisticsWindowNote from={data.from} to={data.to} asOf={data.asOf} />
        </>
      )}
    </StatisticsLayout>
  );
}
