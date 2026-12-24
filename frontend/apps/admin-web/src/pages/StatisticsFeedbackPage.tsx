import { Link } from "@tanstack/react-router";
import { useState } from "react";
import type { FeedbackDailyBucket, StatisticsPeriod } from "../api";
import { DailyTrendChart, type TrendSeries } from "../components/DailyTrendChart";
import { StatisticsFailureState } from "../components/StatisticsFailureState";
import { StatisticsLayout } from "../components/StatisticsLayout";
import { StatisticsMetric } from "../components/StatisticsMetric";
import { StatisticsPeriodPicker } from "../components/StatisticsPeriodPicker";
import { StatisticsStageDistribution } from "../components/StatisticsStageDistribution";
import { StatisticsWindowNote } from "../components/StatisticsWindowNote";
import { LoadingScreen } from "../components/StatusPanel";
import { useFeedbackStatistics } from "../hooks/use-admin-statistics";
import { groupedCountText, replyDurationText } from "../labels";
import { statisticsFailure } from "../statistics-failure";
import { completeDailyBuckets } from "../statistics-time";

function feedbackSeries(daily: readonly FeedbackDailyBucket[]): TrendSeries[] {
  return [
    {
      key: "submitted",
      label: "提交",
      tone: "course",
      values: daily.map((bucket) => bucket.submitted),
    },
    {
      key: "replied",
      label: "回复",
      tone: "section",
      values: daily.map((bucket) => bucket.replied),
    },
  ];
}

/** Correction statistics; handling itself stays on the feedback page. */
export function StatisticsFeedbackPage() {
  const [period, setPeriod] = useState<StatisticsPeriod>("7d");
  const [requestRevision, setRequestRevision] = useState(0);
  const feedback = useFeedbackStatistics(period, requestRevision);
  const data = feedback.data;
  const daily =
    data === undefined
      ? []
      : completeDailyBuckets(data.daily, data.from, data.to, (window) => ({
          ...window,
          submitted: 0,
          replied: 0,
        }));

  return (
    <StatisticsLayout
      current="/statistics/feedback"
      title="纠错统计"
      description="纠错的阶段分布、提交与回复趋势，以及处理耗时。具体处理仍在反馈处理页。"
      toolbar={
        <StatisticsPeriodPicker
          period={period}
          onChange={setPeriod}
          onRefresh={() => setRequestRevision((revision) => revision + 1)}
        />
      }
    >
      {feedback.isPending ? <LoadingScreen label="正在加载纠错统计…" /> : null}
      {feedback.isError ? (
        <StatisticsFailureState
          failure={statisticsFailure(feedback.error, "纠错统计加载失败，请重试。")}
          onRetry={() => void feedback.refetch()}
        />
      ) : null}
      {data === undefined || feedback.isError ? null : (
        <>
          <section className="panel statistics-panel">
            <h3>阶段分布</h3>
            <StatisticsStageDistribution
              total={data.total}
              stages={[
                { key: "pending", label: "待处理", tone: "pending", value: data.pending },
                { key: "inProgress", label: "处理中", tone: "progress", value: data.inProgress },
                { key: "replied", label: "已回复", tone: "replied", value: data.replied },
              ]}
            />
            <dl className="summary-grid">
              <StatisticsMetric label="纠错总数" value={groupedCountText(data.total)} />
              <StatisticsMetric
                label="平均回复耗时"
                value={replyDurationText(data.avgReplySeconds)}
              />
              <StatisticsMetric label="异议次数" value={groupedCountText(data.disputeCount)} />
              <StatisticsMetric label="兜底次数" value={groupedCountText(data.fallbackCount)} />
            </dl>
          </section>
          <section className="panel statistics-panel">
            <h3>按{period === "24h" ? "小时" : "日"}提交与回复</h3>
            <DailyTrendChart
              caption="分别按提交和回复的发生时间统计（北京时间）。"
              buckets={daily}
              series={feedbackSeries(daily)}
              emptyMessage="该周期没有纠错提交或回复记录。"
            />
          </section>
          <p className="panel-hint">
            需要分派或记录结论时，前往
            <Link className="link-button" to="/feedback">
              反馈处理
            </Link>
            。
          </p>
          <StatisticsWindowNote from={data.from} to={data.to} asOf={data.asOf} />
        </>
      )}
    </StatisticsLayout>
  );
}
