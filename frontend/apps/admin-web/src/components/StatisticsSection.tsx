import { ApiError } from "@project2/api-client";
import type { StatisticsFilters } from "../api";
import { useAdminStatistics } from "../hooks/use-admin-statistics";
import { apiStatusMessage } from "../messages";
import { StatisticsReport } from "./StatisticsReport";
import { LoadingScreen } from "./StatusPanel";

type Failure = { unavailable: boolean; message: string };

/**
 * A dependency outage must replace the whole report: keeping the usual grid would print zeros
 * nobody measured. A refused filter is a different, actionable sentence, and every other status
 * keeps the published status wording.
 */
function statisticsFailure(error: unknown): Failure {
  if (error instanceof ApiError) {
    if (error.status === 503) {
      return { unavailable: true, message: "统计暂不可用，请稍后重试。" };
    }
    if (error.status === 400) {
      return { unavailable: false, message: "筛选条件无效，请检查后重试。" };
    }
  }
  return { unavailable: false, message: apiStatusMessage(error, "统计加载失败，请重试。") };
}

/** ST-05 read for the applied filters, with its own loading, failure and unavailable states. */
export function StatisticsSection({
  filters,
  requestRevision,
}: {
  filters: StatisticsFilters;
  requestRevision: number;
}) {
  const statistics = useAdminStatistics(filters, requestRevision);
  if (statistics.isPending) {
    return <LoadingScreen label="正在加载统计…" />;
  }
  if (statistics.isError) {
    const failure = statisticsFailure(statistics.error);
    return (
      <section
        className={failure.unavailable ? "panel statistics-unavailable" : "panel"}
        role="alert"
      >
        <p className={failure.unavailable ? "statistics-failure-message" : "notice notice-error"}>
          {failure.message}
        </p>
        <div className="actions">
          <button
            type="button"
            className="button button-primary"
            onClick={() => void statistics.refetch()}
          >
            重试
          </button>
        </div>
      </section>
    );
  }
  return statistics.data ? <StatisticsReport statistics={statistics.data} /> : null;
}
