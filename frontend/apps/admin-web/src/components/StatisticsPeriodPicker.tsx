import type { StatisticsPeriod } from "../api";
import { statisticsPeriods } from "../hooks/use-admin-statistics";
import { statisticsPeriodLabels } from "../labels";
import { RefreshButton } from "./RefreshButton";

/**
 * One period for the reads below it. Changing it re-reads with the new window; the refresh control
 * re-reads the current window even when nothing else changed.
 */
export function StatisticsPeriodPicker({
  period,
  onChange,
  onRefresh,
}: {
  period: StatisticsPeriod | undefined;
  onChange: (period: StatisticsPeriod) => void;
  onRefresh?: () => void;
}) {
  return (
    <div className="statistics-toolbar">
      <div className="statistics-period" role="group" aria-label="统计周期">
        {statisticsPeriods.map((value) => (
          <button
            key={value}
            type="button"
            className={
              value === period ? "statistics-period-option is-selected" : "statistics-period-option"
            }
            aria-pressed={value === period}
            onClick={() => onChange(value)}
          >
            {statisticsPeriodLabels[value]}
          </button>
        ))}
      </div>
      {onRefresh && <RefreshButton onClick={onRefresh} />}
    </div>
  );
}
