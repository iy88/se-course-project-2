import { utcTimestampText } from "../statistics-time";
import { StatisticsMetric } from "./StatisticsMetric";

/**
 * The window a statistics read actually covered, in UTC. It is printed under the blocks that read
 * it, because the numbers only mean something with the bounds they were measured over.
 */
export function StatisticsWindowNote({
  from,
  to,
  asOf,
}: {
  from: string;
  to: string;
  asOf: string;
}) {
  return (
    <section className="panel statistics-window" aria-label="统计窗口">
      <dl className="summary-grid">
        <StatisticsMetric label="窗口开始（UTC）" value={utcTimestampText(from)} />
        <StatisticsMetric label="窗口结束，不含（UTC）" value={utcTimestampText(to)} />
        <StatisticsMetric label="读取时间（UTC）" value={utcTimestampText(asOf)} />
      </dl>
    </section>
  );
}
