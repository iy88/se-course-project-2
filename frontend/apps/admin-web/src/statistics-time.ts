import type { StatisticsPeriod } from "./api";

/**
 * Bucket labels and window arithmetic for the administrator statistics pages.
 *
 * The published aggregates cut UTC natural days that intersect the requested window, so a chart
 * must draw the buckets it was given: no evenly splitting a total over "7" or "30" points, and no
 * promoting a partial first or last bucket to a whole day.
 */

const dayMs = 24 * 60 * 60 * 1000;

/** The longest daily window a chart may request. The API keeps answering longer summary windows. */
export const chartWindowDays = 31;

export function periodDays(period: StatisticsPeriod): number {
  return period === "7d" ? 7 : 30;
}

/**
 * A half-open window of the same length the statistics endpoints use, for endpoints that take
 * `from`/`to` and only report their read time in the response.
 */
export function periodWindow(period: StatisticsPeriod, now: number): { from: string; to: string } {
  return {
    from: new Date(now - periodDays(period) * dayMs).toISOString(),
    to: new Date(now).toISOString(),
  };
}

/** Keeps the last `chartWindowDays` days of a window; the summary keeps the whole window. */
export function chartWindow(
  from: string,
  to: string,
): { from: string; to: string; truncated: boolean } {
  const fromMs = Date.parse(from);
  const toMs = Date.parse(to);
  if (!Number.isFinite(fromMs) || !Number.isFinite(toMs) || fromMs >= toMs) {
    return { from, to, truncated: false };
  }
  const longest = chartWindowDays * dayMs;
  if (toMs - fromMs <= longest) {
    return { from, to, truncated: false };
  }
  return { from: new Date(toMs - longest).toISOString(), to, truncated: true };
}

const utcDayFormat = new Intl.DateTimeFormat("en-CA", {
  timeZone: "UTC",
  month: "2-digit",
  day: "2-digit",
});

const utcTimestampFormat = new Intl.DateTimeFormat("en-CA", {
  timeZone: "UTC",
  year: "numeric",
  month: "2-digit",
  day: "2-digit",
  hour: "2-digit",
  minute: "2-digit",
  hourCycle: "h23",
});

function utcParts(date: Date, format: Intl.DateTimeFormat): Record<string, string> {
  const parts: Record<string, string> = {};
  for (const part of format.formatToParts(date)) {
    parts[part.type] = part.value;
  }
  return parts;
}

function parsed(value: string): Date | undefined {
  const date = new Date(value);
  return Number.isNaN(date.getTime()) ? undefined : date;
}

/** Axis label of one bucket, in UTC. A partial bucket is marked by the caller, not hidden here. */
export function utcDayText(value: string): string {
  const date = parsed(value);
  if (!date) {
    return "—";
  }
  const parts = utcParts(date, utcDayFormat);
  return `${parts.month}-${parts.day}`;
}

/** Renders an API timestamp in UTC with its zone spelled out, never as an unlabelled local time. */
export function utcTimestampText(value: string): string {
  const date = parsed(value);
  if (!date) {
    return "—";
  }
  const parts = utcParts(date, utcTimestampFormat);
  return `${parts.year}-${parts.month}-${parts.day} ${parts.hour}:${parts.minute} UTC`;
}

/**
 * A bucket is a whole UTC day only when both ends are UTC midnight. The first and last bucket of a
 * window are usually partial, and a chart must not draw them as a full day.
 */
export function isPartialDayBucket(bucketFrom: string, bucketTo: string): boolean {
  const from = parsed(bucketFrom);
  const to = parsed(bucketTo);
  if (!from || !to) {
    return false;
  }
  return from.getTime() % dayMs !== 0 || to.getTime() % dayMs !== 0;
}
