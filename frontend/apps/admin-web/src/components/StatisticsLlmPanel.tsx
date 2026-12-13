import type { AdminStatistics } from "../api";
import { groupedCountText, statisticsTokenText } from "../labels";
import { StatisticsMetric } from "./StatisticsMetric";

/**
 * The same published LLM totals as ST-06, without the model filter. A token total the window never
 * reported stays unknown, so it is never shown as a zero.
 */
export function StatisticsLlmPanel({ llm }: { llm: AdminStatistics["llm"] }) {
  return (
    <section className="panel statistics-block" aria-labelledby="statistics-llm-heading">
      <h3 id="statistics-llm-heading">模型用量</h3>
      <dl className="summary-grid">
        <StatisticsMetric label="未出站" value={groupedCountText(llm.prepared)} />
        <StatisticsMetric label="已发送" value={groupedCountText(llm.calls)} />
        <StatisticsMetric label="成功" value={groupedCountText(llm.succeeded)} />
        <StatisticsMetric label="失败" value={groupedCountText(llm.failed)} />
        <StatisticsMetric label="结果不明" value={groupedCountText(llm.unknown)} />
        <StatisticsMetric label="重试" value={groupedCountText(llm.retried)} />
        <StatisticsMetric label="用量未知条数" value={groupedCountText(llm.unknownUsage)} />
        <StatisticsMetric label="输入 Token" value={statisticsTokenText(llm.tokensIn)} />
        <StatisticsMetric label="输出 Token" value={statisticsTokenText(llm.tokensOut)} />
        <StatisticsMetric label="总 Token" value={statisticsTokenText(llm.totalTokens)} />
      </dl>
      <p className="panel-hint">未出站不计入已发送；Token 缺失时显示未知。</p>
    </section>
  );
}
