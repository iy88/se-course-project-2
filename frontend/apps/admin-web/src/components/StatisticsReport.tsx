import type { AdminStatistics } from "../api";
import { formatDateTime } from "../labels";
import { StatisticsFeedbackPanel } from "./StatisticsFeedbackPanel";
import { StatisticsLearningPanel } from "./StatisticsLearningPanel";
import { StatisticsLlmPanel } from "./StatisticsLlmPanel";
import { StatisticsObjectPanel } from "./StatisticsObjectPanel";

/**
 * ST-05 is one read with four groups. The read time goes last because it describes the whole
 * snapshot, not any single block.
 */
export function StatisticsReport({ statistics }: { statistics: AdminStatistics }) {
  return (
    <div className="page-stack">
      <div className="statistics-grid">
        <StatisticsObjectPanel dimension={statistics.object} />
        <StatisticsFeedbackPanel feedback={statistics.feedback} />
        <StatisticsLearningPanel learning={statistics.learning} />
        <StatisticsLlmPanel llm={statistics.llm} />
      </div>
      <p className="panel-hint statistics-as-of">统计读取时间 {formatDateTime(statistics.asOf)}</p>
    </div>
  );
}
