import { groupedCountText } from "../labels";

export type StageEntry = { key: string; label: string; tone: string; value: number };

/**
 * The stage snapshot as horizontal bars. Each bar is drawn against the largest stage, and the count
 * and its share of the total are printed next to it, so the picture and the numbers agree.
 */
export function StatisticsStageDistribution({
  stages,
  total,
}: {
  stages: readonly StageEntry[];
  total: number;
}) {
  const peak = stages.reduce((highest, stage) => Math.max(highest, stage.value), 1);
  return (
    <ul className="stage-bars">
      {stages.map((stage) => (
        <li key={stage.key} className="stage-bar">
          <span className="stage-bar-label">{stage.label}</span>
          <span className="stage-bar-track">
            <span
              className={`stage-bar-fill tone-${stage.tone}`}
              style={{ width: `${Math.round((stage.value / peak) * 100)}%` }}
            />
          </span>
          <span className="stage-bar-value">
            {groupedCountText(stage.value)}
            <span className="stage-bar-share">
              {total > 0 ? `${Math.round((stage.value / total) * 100)}%` : "—"}
            </span>
          </span>
        </li>
      ))}
    </ul>
  );
}
