import { StatisticsLayout } from "../components/StatisticsLayout";
import { ModelUsagePage } from "./ModelUsagePage";

/** The model usage page keeps its own filters, summary, daily trend, and detail table. */
export function StatisticsModelUsagePage() {
  return (
    <StatisticsLayout current="/statistics/model-usage" title="模型用量">
      <ModelUsagePage />
    </StatisticsLayout>
  );
}
