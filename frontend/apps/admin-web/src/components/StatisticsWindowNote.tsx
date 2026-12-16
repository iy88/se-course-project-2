import { beijingTimestampText } from "../statistics-time";
import { StatisticsMetric } from "./StatisticsMetric";

/**
 * The window a statistics read actually covered, in Beijing time. It is printed under the blocks that read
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
        <StatisticsMetric label="窗口开始（北京时间）" value={beijingTimestampText(from)} />
        <StatisticsMetric label="窗口结束，不含（北京时间）" value={beijingTimestampText(to)} />
        <StatisticsMetric label="读取时间（北京时间）" value={beijingTimestampText(asOf)} />
      </dl>
    </section>
  );
}
