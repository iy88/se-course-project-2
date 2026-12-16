import { StatisticsLayout } from "../components/StatisticsLayout";
import { ModelUsagePage } from "./ModelUsagePage";

/** The model usage page keeps its own filters, summary, daily trend, and detail table. */
export function StatisticsModelUsagePage() {
  return (
    <StatisticsLayout
      current="/statistics/model-usage"
      title="模型用量"
      description="按时间窗、模型、用途和结果查看汇总、按日趋势与逐请求明细。"
    >
      <ModelUsagePage />
    </StatisticsLayout>
  );
}
