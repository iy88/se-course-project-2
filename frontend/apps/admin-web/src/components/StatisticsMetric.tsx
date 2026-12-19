/** One labelled count inside a statistics block; the caller words a missing value. */
export function StatisticsMetric({ label, value }: { label: string; value: string }) {
  return (
    <div className="summary-metric">
      <dt>{label}</dt>
      <dd>{value}</dd>
    </div>
  );
}
