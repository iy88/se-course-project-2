import { groupedCountText } from "../labels";

export type ModelComparisonSeries = {
  key: string;
  label: string;
  tone: string;
};

export type ModelComparisonRow = {
  key: string;
  provider: string;
  model: string;
  note?: string;
  values: Readonly<Record<string, number | null>>;
};

function peakOf(
  rows: readonly ModelComparisonRow[],
  series: readonly ModelComparisonSeries[],
): number {
  let peak = 0;
  for (const row of rows) {
    for (const entry of series) {
      const value = row.values[entry.key] ?? null;
      if (value !== null && value > peak) peak = value;
    }
  }
  return peak === 0 ? 1 : peak;
}

function widthOf(value: number, peak: number): string {
  if (value <= 0) return "0%";
  return `${Math.max(2, Math.round((value / peak) * 100))}%`;
}

/** Horizontal grouped bars compare provider + model rows without mixing call counts and Token scales. */
export function ModelComparisonChart({
  chartKey,
  caption,
  description,
  rows,
  series,
}: {
  chartKey: string;
  caption: string;
  description?: string;
  rows: readonly ModelComparisonRow[];
  series: readonly ModelComparisonSeries[];
}) {
  if (rows.length === 0) return null;
  const peak = peakOf(rows, series);
  return (
    <figure className="model-comparison-chart" data-chart={chartKey} data-model-count={rows.length}>
      <figcaption className="daily-chart-caption">{caption}</figcaption>
      {description === undefined ? null : <p className="panel-hint">{description}</p>}
      <ul className="daily-chart-legend">
        {series.map((entry) => (
          <li key={entry.key} className="daily-chart-legend-item">
            <span className={`daily-chart-swatch tone-${entry.tone}`} aria-hidden="true" />
            {entry.label}
          </li>
        ))}
      </ul>
      <div className="model-comparison-rows">
        {rows.map((row) => (
          <div className="model-comparison-row" key={row.key} data-model={row.key}>
            <div className="model-comparison-heading">
              <span className="model-comparison-name">
                <span className="model-comparison-provider">{row.provider}</span>
                <span className="model-comparison-model">{row.model}</span>
              </span>
              {row.note === undefined ? null : (
                <span className="model-comparison-note">{row.note}</span>
              )}
            </div>
            <div className="model-comparison-bars">
              {series.map((entry) => {
                const value = row.values[entry.key] ?? null;
                return (
                  <div
                    className="model-comparison-bar-row"
                    key={entry.key}
                    data-series={entry.key}
                    data-value={value === null ? "" : String(value)}
                  >
                    <span className="model-comparison-bar-label">{entry.label}</span>
                    <span className="model-comparison-track" aria-hidden="true">
                      {value === null ? null : (
                        <span
                          className={`model-comparison-fill tone-${entry.tone}`}
                          style={{ width: widthOf(value, peak) }}
                        />
                      )}
                    </span>
                    <span className="model-comparison-value">
                      {value === null ? "未报告" : groupedCountText(value)}
                    </span>
                  </div>
                );
              })}
            </div>
          </div>
        ))}
      </div>
    </figure>
  );
}
