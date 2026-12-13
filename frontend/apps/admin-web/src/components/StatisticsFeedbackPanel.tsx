import type { AdminStatistics } from "../api";
import { groupedCountText, replyDurationText } from "../labels";
import { StatisticsMetric } from "./StatisticsMetric";

export function StatisticsFeedbackPanel({ feedback }: { feedback: AdminStatistics["feedback"] }) {
  return (
    <section className="panel statistics-block" aria-labelledby="statistics-feedback-heading">
      <h3 id="statistics-feedback-heading">反馈</h3>
      <dl className="summary-grid">
        <StatisticsMetric label="反馈总数" value={groupedCountText(feedback.total)} />
        <StatisticsMetric label="待处理" value={groupedCountText(feedback.pending)} />
        <StatisticsMetric label="处理中" value={groupedCountText(feedback.inProgress)} />
        <StatisticsMetric label="已回复" value={groupedCountText(feedback.replied)} />
        <StatisticsMetric
          label="平均回复耗时"
          value={replyDurationText(feedback.avgReplySeconds)}
        />
        <StatisticsMetric label="异议次数" value={groupedCountText(feedback.disputeCount)} />
        <StatisticsMetric label="兜底次数" value={groupedCountText(feedback.fallbackCount)} />
      </dl>
    </section>
  );
}
