import type { ModelUsageSummary } from "../api";
import { formatDateTime, statisticsTokenText } from "../labels";

function metric(label: string, value: string) {
  return (
    <div className="summary-metric" key={label}>
      <dt>{label}</dt>
      <dd>{value}</dd>
    </div>
  );
}

/**
 * The summary covers the whole filtered window and is read from its own request, so it never
 * changes with the details page. Token totals count missing usage as 0 and keep unknownUsage separate.
 */
export function ModelUsageSummaryPanel({ summary }: { summary: ModelUsageSummary }) {
  return (
    <>
      <h3>汇总</h3>
      <dl className="summary-grid">
        {metric("已发送", String(summary.calls))}
        {metric("成功", String(summary.succeeded))}
        {metric("失败", String(summary.failed))}
        {metric("结果不明", String(summary.unknown))}
        {metric("重试", String(summary.retried))}
        {metric("未出站", String(summary.prepared))}
        {metric("输入 Token", statisticsTokenText(summary.tokensIn))}
        {metric("输出 Token", statisticsTokenText(summary.tokensOut))}
        {metric("总 Token", statisticsTokenText(summary.totalTokens))}
        {metric("用量未知条数", String(summary.unknownUsage))}
      </dl>
      <h3>按模型汇总</h3>
      {summary.byModel.length === 0 ? (
        <p className="panel-hint">该时间窗没有模型调用。</p>
      ) : (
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
                  <td>{row.unknownUsage}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
      <p className="panel-hint">
        Token 合计按供应商实报值累加，缺失用量按 0 计；用量未知条数单列。汇总读取时间{" "}
        {formatDateTime(summary.asOf)}
      </p>
    </>
  );
}
