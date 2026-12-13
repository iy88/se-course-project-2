import type { AdminStatistics } from "../api";
import { groupedCountText } from "../labels";
import { StatisticsMetric } from "./StatisticsMetric";

/** Active students counts anyone who visited or asked in the window; the question count is zero. */
export function StatisticsLearningPanel({ learning }: { learning: AdminStatistics["learning"] }) {
  return (
    <section className="panel statistics-block" aria-labelledby="statistics-learning-heading">
      <h3 id="statistics-learning-heading">学习</h3>
      <dl className="summary-grid">
        <StatisticsMetric label="活跃学生" value={groupedCountText(learning.activeStudents)} />
        <StatisticsMetric label="课程访问" value={groupedCountText(learning.courseVisits)} />
        <StatisticsMetric label="节访问" value={groupedCountText(learning.sectionVisits)} />
        <StatisticsMetric label="资料访问" value={groupedCountText(learning.materialVisits)} />
        <StatisticsMetric label="提问" value={groupedCountText(learning.questions)} />
      </dl>
      <p className="panel-hint">提问在本次迭代固定为 0。</p>
    </section>
  );
}
