import { beijingDayText, beijingTimestampText, isPartialDayBucket } from "../statistics-time";

/** One plotted measure. `null` is an unknown value and is never drawn as a measured zero. */
export type TrendSeries = {
  key: string;
  label: string;
  tone: string;
  values: readonly (number | null)[];
};

export type TrendBucket = { bucketFrom: string; bucketTo: string };

/** Height of the plotting area in pixels; bar heights are derived from it, not from percentages. */
const plotHeight = 144;

function peakOf(series: readonly TrendSeries[]): number {
  let peak = 0;
  for (const entry of series) {
    for (const value of entry.values) {
      if (value !== null && value > peak) peak = value;
    }
  }
  return peak === 0 ? 1 : peak;
}

function barHeight(value: number | null, peak: number): string {
  if (value === null || value <= 0) return "2px";
  return `${Math.max(2, Math.round((value / peak) * plotHeight))}px`;
}

function valueText(value: number | null): string {
  return value === null ? "未知" : value.toLocaleString("en-US");
}

function bucketTitle(bucket: TrendBucket, index: number): string {
  return `第 ${index + 1} 桶（北京时间）：${beijingTimestampText(bucket.bucketFrom)} 至 ${beijingTimestampText(bucket.bucketTo)}`;
}

function DailyChartLegend({ series }: { series: readonly TrendSeries[] }) {
  return (
    <ul className="daily-chart-legend">
      {series.map((entry) => (
        <li key={entry.key} className="daily-chart-legend-item">
          <span className={`daily-chart-swatch tone-${entry.tone}`} aria-hidden="true" />
          {entry.label}
        </li>
      ))}
    </ul>
  );
}

function DailyChartBucket({
  bucket,
  index,
  series,
  peak,
  hourly,
}: {
  bucket: TrendBucket;
  index: number;
  series: readonly TrendSeries[];
  peak: number;
  hourly: boolean;
}) {
  const partial = !hourly && isPartialDayBucket(bucket.bucketFrom, bucket.bucketTo);
  return (
    <div
      className="daily-chart-bucket"
      data-bucket-from={bucket.bucketFrom}
      title={bucketTitle(bucket, index)}
    >
      <div className="daily-chart-bars">
        {series.map((entry) => {
          const value = entry.values[index] ?? null;
          const classes = [
            "daily-chart-bar",
            `tone-${entry.tone}`,
            value === null ? "is-unknown" : "",
            value === 0 ? "is-zero" : "",
          ]
            .filter(Boolean)
            .join(" ");
          return (
            <span
              key={entry.key}
              className={classes}
              style={{ height: barHeight(value, peak) }}
              data-series={entry.key}
              data-value={value === null ? "" : String(value)}
              title={`${bucketTitle(bucket, index)} · ${entry.label}：${valueText(value)}`}
            />
          );
        })}
      </div>
      <span className={partial ? "daily-chart-tick is-partial" : "daily-chart-tick"}>
        {hourly
          ? beijingTimestampText(bucket.bucketFrom).slice(-5)
          : beijingDayText(bucket.bucketFrom)}
        {partial ? "*" : ""}
      </span>
    </div>
  );
}

function DailyChartTable({
  caption,
  buckets,
  series,
}: {
  caption: string;
  buckets: readonly TrendBucket[];
  series: readonly TrendSeries[];
}) {
  return (
    <table className="daily-chart-table">
      <caption>{caption}（分时段数值）</caption>
      <thead>
        <tr>
          <th scope="col">北京时间段</th>
          {series.map((entry) => (
            <th key={entry.key} scope="col">
              {entry.label}
            </th>
          ))}
        </tr>
      </thead>
      <tbody>
        {buckets.map((bucket, index) => (
          <tr key={bucket.bucketFrom}>
            <th scope="row">
              {beijingTimestampText(bucket.bucketFrom)} 至 {beijingTimestampText(bucket.bucketTo)}
              （北京时间）
            </th>
            {series.map((entry) => (
              <td key={entry.key}>{valueText(entry.values[index] ?? null)}</td>
            ))}
          </tr>
        ))}
      </tbody>
    </table>
  );
}

/**
 * Daily buckets drawn as grouped bars with plain CSS. Callers complete successful responses to
 * Asia/Shanghai calendar days first, so a partial first or last day stays partial and missing days
 * show zero slots.
 *
 * Nothing here adds rows up or spreads a total over the buckets; the aggregate totals are printed by
 * the panels that read them. The same values are repeated in a screen-reader table.
 */
export function DailyTrendChart({
  caption,
  description,
  buckets,
  series,
  emptyMessage,
}: {
  caption: string;
  description?: string;
  buckets: readonly TrendBucket[];
  series: readonly TrendSeries[];
  emptyMessage: string;
}) {
  if (buckets.length === 0) {
    return (
      <div className="statistics-empty">
        <p>{emptyMessage}</p>
      </div>
    );
  }
  const hourly =
    buckets.length === 24 &&
    buckets.every((b) => Date.parse(b.bucketTo) - Date.parse(b.bucketFrom) === 3600000);
  const peak = peakOf(series);
  const hasUnknown = series.some((entry) => entry.values.includes(null));
  return (
    <figure className="daily-chart" data-bucket-count={buckets.length} data-hourly={hourly}>
      <figcaption className="daily-chart-caption">{caption}</figcaption>
      {description === undefined ? null : <p className="panel-hint">{description}</p>}
      <DailyChartLegend series={series} />
      <div
        className="daily-chart-plot"
        style={{ gridTemplateColumns: `repeat(${buckets.length}, minmax(0, 1fr))` }}
      >
        {buckets.map((bucket, index) => (
          <DailyChartBucket
            key={bucket.bucketFrom}
            bucket={bucket}
            index={index}
            series={series}
            peak={peak}
            hourly={hourly}
          />
        ))}
      </div>
      <p className="panel-hint daily-chart-note">
        {hourly ? "每列为连续 1 小时，横轴显示北京时间。" : "* 表示当天仅统计部分时段。"}
        {hasUnknown ? "斜纹表示结果未知。" : ""}
      </p>
      <div className="visually-hidden">
        <DailyChartTable caption={caption} buckets={buckets} series={series} />
      </div>
    </figure>
  );
}
