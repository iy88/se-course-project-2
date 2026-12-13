import type { ModelUsageSummary } from "../api";
import { formatDateTime, tokenValueText } from "../labels";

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
 * changes with the details page. Token totals are null when no call reported a value.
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
        {metric("已知输入 Token", tokenValueText(summary.tokensIn))}
        {metric("已知输出 Token", tokenValueText(summary.tokensOut))}
        {metric("已知总 Token", tokenValueText(summary.totalTokens))}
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
                  <td>{tokenValueText(row.tokensIn)}</td>
                  <td>{tokenValueText(row.tokensOut)}</td>
                  <td>{tokenValueText(row.totalTokens)}</td>
                  <td>{row.unknownUsage}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
      <p className="panel-hint">汇总读取时间 {formatDateTime(summary.asOf)}</p>
    </>
  );
}
