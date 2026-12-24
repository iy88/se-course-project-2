import { useState } from "react";
import type { LearningDailyBucket, StatisticsPeriod } from "../api";
import { DailyTrendChart } from "../components/DailyTrendChart";
import { StatisticsFailureState } from "../components/StatisticsFailureState";
import { StatisticsLayout } from "../components/StatisticsLayout";
import { StatisticsMetric } from "../components/StatisticsMetric";
import { StatisticsPeriodPicker } from "../components/StatisticsPeriodPicker";
import { StatisticsWindowNote } from "../components/StatisticsWindowNote";
import { LoadingScreen } from "../components/StatusPanel";
import { useLearningStatistics } from "../hooks/use-admin-statistics";
import { groupedCountText } from "../labels";
import { learningStudentSeries, learningVisitSeries } from "../statistics-series";
import { statisticsFailure } from "../statistics-failure";
import { completeDailyBuckets } from "../statistics-time";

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
  const unit = period === "24h" ? "小时" : "日";
  const daily =
    data === undefined
      ? []
      : completeDailyBuckets(data.daily, data.from, data.to, (window) => ({
          ...window,
          activeStudents: 0,
          questionCount: 0,
          courseVisits: 0,
          sectionVisits: 0,
          materialVisits: 0,
        }));

  return (
    <StatisticsLayout
      current="/statistics/learning"
      title="学习统计"
      description="查看学生提问、访问与变化趋势。"
      toolbar={
        <StatisticsPeriodPicker
          period={period}
          onChange={setPeriod}
          onRefresh={() => setRequestRevision((revision) => revision + 1)}
        />
      }
    >
      {learning.isPending ? <LoadingScreen label="正在加载学习统计…" /> : null}
      {learning.isError ? (
        <StatisticsFailureState
          failure={statisticsFailure(learning.error, "学习统计加载失败，请重试。")}
          onRetry={() => void learning.refetch()}
        />
      ) : null}
      {data === undefined || learning.isError ? null : (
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
            <h3 id="learning-trend-heading">按{unit}访问趋势</h3>
            <DailyTrendChart
              caption={`课程、节、资料每${unit}访问次数（北京时间）`}
              buckets={daily}
              series={learningVisitSeries(daily)}
              emptyMessage="该周期没有访问数据。"
            />
          </section>
          <section
            className="panel statistics-panel"
            aria-labelledby="learning-daily-students-heading"
          >
            <h3 id="learning-daily-students-heading">每{unit}活跃学生</h3>
            <DailyTrendChart
              caption={`每${unit}活跃学生人数（北京时间）`}
              description="单独成图：人数与访问次数不是同一刻度，也不相加。"
              buckets={daily}
              series={learningStudentSeries(daily)}
              emptyMessage="该周期没有活跃学生数据。"
            />
          </section>
          <QuestionActivity total={data.questionCount} daily={daily} />
          <StatisticsWindowNote from={data.from} to={data.to} asOf={data.asOf} />
        </>
      )}
    </StatisticsLayout>
  );
}

function QuestionActivity({
  total,
  daily,
}: {
  total: number | undefined;
  daily: readonly LearningDailyBucket[];
}) {
  return (
    <section className="panel statistics-panel" aria-labelledby="learning-questions-heading">
      <h3 id="learning-questions-heading">学生新增提问</h3>
      <p className="statistics-figure">
        {total === undefined ? "暂不可用" : groupedCountText(total)}
      </p>
      <p className="panel-hint">每个问题只统计首次提问，编辑问题和重新生成回答不重复计数。</p>
      {total !== undefined && daily.every((bucket) => bucket.questionCount !== undefined) ? (
        <DailyTrendChart
          caption="新增提问次数（北京时间）"
          buckets={daily}
          series={[
            {
              key: "questionCount",
              label: "新增提问",
              tone: "section",
              values: daily.map((bucket) => bucket.questionCount ?? 0),
            },
          ]}
          emptyMessage="该周期没有新增提问。"
        />
      ) : null}
    </section>
  );
}
