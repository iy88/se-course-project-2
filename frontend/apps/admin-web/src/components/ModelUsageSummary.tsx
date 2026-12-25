import type { ModelUsageSummary } from "../model-usage-api";
import { formatDateTime, statisticsTokenText } from "../labels";
import {
  ModelComparisonChart,
  type ModelComparisonRow,
  type ModelComparisonSeries,
} from "./ModelComparisonChart";

const resultSeries: readonly ModelComparisonSeries[] = [
  { key: "calls", label: "已发送", tone: "course" },
  { key: "succeeded", label: "成功", tone: "section" },
  { key: "failed", label: "失败", tone: "material" },
  { key: "unknown", label: "结果不明", tone: "pending" },
];

const tokenSeries: readonly ModelComparisonSeries[] = [
  { key: "tokensIn", label: "输入 Token", tone: "course" },
  { key: "tokensOut", label: "输出 Token", tone: "section" },
  { key: "totalTokens", label: "总 Token", tone: "students" },
];

function metric(label: string, value: string) {
  return (
    <div className="summary-metric" key={label}>
      <dt>{label}</dt>
      <dd>{value}</dd>
    </div>
  );
}

function inFlight(row: Pick<ModelUsageSummary, "calls" | "succeeded" | "failed" | "unknown">) {
  return row.calls - row.succeeded - row.failed - row.unknown;
}

function resultRows(summary: ModelUsageSummary): ModelComparisonRow[] {
  return summary.byModel.map((row) => {
    const notes: string[] = [];
    const pending = inFlight(row);
    if (pending > 0) notes.push(`已发送未结束 ${pending}`);
    if (row.prepared > pending) notes.push(`未出站 ${row.prepared - pending}`);
    if (row.authorizedUnsentCount > 0) notes.push(`已授权未确认 ${row.authorizedUnsentCount}`);
    if (row.retried > 0) notes.push(`重试 ${row.retried}`);
    return {
      key: `${row.provider}:${row.model}`,
      provider: row.provider,
      model: row.model,
      ...(notes.length === 0 ? {} : { note: notes.join(" · ") }),
      values: {
        calls: row.calls,
        succeeded: row.succeeded,
        failed: row.failed,
        unknown: row.unknown,
      },
    };
  });
}

function tokenRows(summary: ModelUsageSummary): ModelComparisonRow[] {
  return summary.byModel.map((row) => ({
    key: `${row.provider}:${row.model}`,
    provider: row.provider,
    model: row.model,
    ...(row.unknownUsage > 0 ? { note: `用量未知 ${row.unknownUsage} 条` } : {}),
    values: {
      tokensIn: row.tokensIn,
      tokensOut: row.tokensOut,
      totalTokens: row.totalTokens,
    },
  }));
}

function UsageMetrics({ summary }: { summary: ModelUsageSummary }) {
  return (
    <>
      <h3>汇总</h3>
      {summary.unknownUsage > 0 ? (
        <p className="panel-hint">
          {summary.unknownUsage} 次调用存在用量缺失，合计仅包含已报告的数据。
        </p>
      ) : null}
      <dl className="summary-grid">
        {metric("已发送", String(summary.calls))}
        {metric("成功", String(summary.succeeded))}
        {metric("失败", String(summary.failed))}
        {metric("结果不明", String(summary.unknown))}
        {metric("重试", String(summary.retried))}
        {metric("未出站", String(summary.prepared - inFlight(summary)))}
        {inFlight(summary) > 0 && metric("已发送未结束", String(inFlight(summary)))}
        {summary.authorizedUnsentCount > 0 &&
          metric("已授权未确认", String(summary.authorizedUnsentCount))}
        {metric("输入 Token", statisticsTokenText(summary.tokensIn))}
        {metric("输出 Token", statisticsTokenText(summary.tokensOut))}
        {metric("总 Token", statisticsTokenText(summary.totalTokens))}
        {metric("缓存命中 Token（输入）", statisticsTokenText(summary.cacheHitInputTokens))}
        {metric("用量未知条数", String(summary.unknownUsage))}
      </dl>
    </>
  );
}

/**
 * The summary covers the whole filtered window and is read from its own request, so it never
 * changes with the details page. Only reported tokens contribute to the totals.
 */
export function ModelUsageSummaryPanel({ summary }: { summary: ModelUsageSummary }) {
  const results = resultRows(summary);
  const tokens = tokenRows(summary);
  return (
    <>
      <UsageMetrics summary={summary} />
      {summary.byModel.length === 0 ? (
        <>
          <h3>按模型比较</h3>
          <p className="panel-hint">该时间窗没有模型调用。</p>
        </>
      ) : (
        <>
          <h3>按模型比较</h3>
          <div className="model-comparison-charts">
            <ModelComparisonChart
              chartKey="results"
              caption="调用结果（次数）"
              description="按供应商和模型 ID 分组；次数与 Token 分图展示。"
              rows={results}
              series={resultSeries}
            />
            <ModelComparisonChart
              chartKey="tokens"
              caption="Token 用量"
              description="各项只累计已报告的 Token，缺失用量的调用单独计数。"
              rows={tokens}
              series={tokenSeries}
            />
          </div>
          <h3>按模型汇总</h3>
          <div
            className="table-scroll"
            role="region"
            aria-labelledby="model-by-model-caption"
            tabIndex={0}
          >
            <table className="table">
              <caption id="model-by-model-caption" className="visually-hidden">
                按模型汇总
              </caption>
              <thead>
                <tr>
                  <th scope="col">供应商</th>
                  <th scope="col">模型 ID</th>
                  <th scope="col">已发送</th>
                  <th scope="col">成功</th>
                  <th scope="col">失败</th>
                  <th scope="col">结果不明</th>
                  <th scope="col">重试</th>
                  <th scope="col">输入 Token</th>
                  <th scope="col">输出 Token</th>
                  <th scope="col">总 Token</th>
                  <th scope="col">缓存命中 Token（输入）</th>
                  <th scope="col">用量未知</th>
                </tr>
              </thead>
              <tbody>
                {summary.byModel.map((row) => (
                  <tr key={`${row.provider}:${row.model}`}>
                    <td>{row.provider}</td>
                    <td>{row.model}</td>
                    <td>{row.calls}</td>
                    <td>{row.succeeded}</td>
                    <td>{row.failed}</td>
                    <td>{row.unknown}</td>
                    <td>{row.retried}</td>
                    <td>{statisticsTokenText(row.tokensIn)}</td>
                    <td>{statisticsTokenText(row.tokensOut)}</td>
                    <td>{statisticsTokenText(row.totalTokens)}</td>
                    <td>{statisticsTokenText(row.cacheHitInputTokens)}</td>
                    <td>{row.unknownUsage}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </>
      )}
      <p className="panel-hint">
        Token 合计只含供应商实报值。未报告的字段不参与合计。汇总读取时间{" "}
        {formatDateTime(summary.asOf)}
      </p>
    </>
  );
}
