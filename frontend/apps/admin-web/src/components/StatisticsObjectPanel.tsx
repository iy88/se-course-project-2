import type { AdminStatistics } from "../api";
import { groupedCountText, statisticsObjectTypeLabels } from "../labels";
import { StatisticsMetric } from "./StatisticsMetric";

/**
 * The object dimension exists only when the request named one. Without it the block says so
 * instead of printing zeros, which would read as a measured empty object.
 */
export function StatisticsObjectPanel({ dimension }: { dimension: AdminStatistics["object"] }) {
  return (
    <section className="panel statistics-block" aria-labelledby="statistics-object-heading">
      <h3 id="statistics-object-heading">对象维度</h3>
      {dimension === null ? (
        <p className="panel-hint">未选择单个对象，不显示该维度的学生数与访问量。</p>
      ) : (
        <>
          <p className="statistics-object-id">
            {statisticsObjectTypeLabels[dimension.objectType]}：<code>{dimension.objectId}</code>
          </p>
          <dl className="summary-grid">
            <StatisticsMetric
              label="累计学生数"
              value={groupedCountText(dimension.studentsTotal)}
            />
            <StatisticsMetric
              label="周期访问量"
              value={groupedCountText(dimension.visitsInPeriod)}
            />
          </dl>
        </>
      )}
    </section>
  );
}
