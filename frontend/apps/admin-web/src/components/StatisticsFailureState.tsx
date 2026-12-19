import type { StatisticsFailure } from "../statistics-failure";
import { failureHeadline } from "../statistics-failure";

/**
 * A failed read replaced by one sentence and a retry. It never renders the numbers the same block
 * would have shown: an unread value must not look like a measured zero.
 */
export function StatisticsFailureState({
  failure,
  onRetry,
}: {
  failure: StatisticsFailure;
  onRetry: () => void;
}) {
  return (
    <div
      className={
        failure.kind === "unavailable" ? "statistics-failure is-unavailable" : "statistics-failure"
      }
      role="alert"
    >
      <p className="statistics-failure-headline">{failureHeadline(failure)}</p>
      <p className="panel-hint">{failure.message}</p>
      <div className="actions">
        <button type="button" className="button button-sm" onClick={onRetry}>
          重试
        </button>
      </div>
    </div>
  );
}
