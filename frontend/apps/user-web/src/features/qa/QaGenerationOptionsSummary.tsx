import "./qa-generation-options.css";
import type { QaGenerationOptionsSummaryProps } from "@project2/api-client";
import { summarizeGenerationOptions } from "@project2/api-client";

/** Frozen option projection shown beside an answer version, including legacy rows. */
export function QaGenerationOptionsSummary({
  options,
  disabled = false,
}: QaGenerationOptionsSummaryProps) {
  const summary = summarizeGenerationOptions(options);
  if (summary.legacy) {
    return (
      <div className="qa-generation-summary qa-generation-summary-legacy" aria-disabled={disabled}>
        <span>旧版回答：未记录生成选项配置</span>
      </div>
    );
  }
  return (
    <div className="qa-generation-summary" aria-label="本条回答的生成选项">
      <span>查询改写：{summary.queryRewriteLabel}</span>
      <span>思考档位：{summary.effectiveThinkingLabel}</span>
      <span>选项版本：{summary.version}</span>
      {summary.differsFromRequested ? (
        <span className="qa-generation-summary-warning">
          请求配置与实际生效不同（请求：查询改写
          {options?.requested.queryRewriteEnabled ? "开启" : "关闭"}，思考档位
          {summary.requestedThinkingLabel}）
        </span>
      ) : null}
    </div>
  );
}
