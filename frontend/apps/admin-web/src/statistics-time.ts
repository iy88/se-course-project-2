import type { StatisticsPeriod } from "./api";

/**
 * Bucket labels and window arithmetic for the administrator statistics pages.
 *
 * The backend aggregates in Asia/Shanghai natural days and returns only days with facts. The
 * frontend completes a successful response with zero-filled missing days, preserves partial first
 * and last buckets, and renders every label and tooltip in Beijing time.
 */

const dayMs = 24 * 60 * 60 * 1000;
const businessZone = "Asia/Shanghai";
// Asia/Shanghai is UTC+8 without daylight saving time for the supported window.
const businessOffsetMs = 8 * 60 * 60 * 1000;

/** The longest daily window a chart may request. The API keeps answering longer summary windows. */
export const chartWindowDays = 31;

export type DailyBucketWindow = { bucketFrom: string; bucketTo: string };
type DayWindow = DailyBucketWindow & { dayKey: string };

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

const dayLabelFormat = new Intl.DateTimeFormat("en-CA", {
  timeZone: businessZone,
  month: "2-digit",
  day: "2-digit",
});

const timestampFormat = new Intl.DateTimeFormat("en-CA", {
  timeZone: businessZone,
  year: "numeric",
  month: "2-digit",
  day: "2-digit",
  hour: "2-digit",
  minute: "2-digit",
  hourCycle: "h23",
});

const dayKeyFormat = new Intl.DateTimeFormat("en-CA", {
  timeZone: businessZone,
  year: "numeric",
  month: "2-digit",
  day: "2-digit",
});

function partsOf(date: Date, format: Intl.DateTimeFormat): Record<string, string> {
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

function dayKeyOf(date: Date): string {
  const parts = partsOf(date, dayKeyFormat);
  return `${parts.year}-${parts.month}-${parts.day}`;
}

function iso(milliseconds: number): string {
  return new Date(milliseconds).toISOString().replace(".000Z", "Z");
}

function dayStartMs(dayKey: string): number {
  return Date.parse(`${dayKey}T00:00:00+08:00`);
}

function nextDayKey(dayKey: string): string {
  const date = new Date(`${dayKey}T00:00:00Z`);
  date.setUTCDate(date.getUTCDate() + 1);
  return date.toISOString().slice(0, 10);
}

function businessDayWindows(from: string, to: string): DayWindow[] {
  const fromDate = parsed(from);
  const toDate = parsed(to);
  if (!fromDate || !toDate || fromDate.getTime() >= toDate.getTime()) {
    return [];
  }
  const fromMs = fromDate.getTime();
  const toMs = toDate.getTime();
  const lastDay = dayKeyOf(new Date(toMs - 1));
  const windows: DayWindow[] = [];
  let dayKey = dayKeyOf(fromDate);
  while (dayKey <= lastDay) {
    const startMs = dayStartMs(dayKey);
    const endMs = dayStartMs(nextDayKey(dayKey));
    const clippedFromMs = Math.max(fromMs, startMs);
    const clippedToMs = Math.min(toMs, endMs);
    if (clippedFromMs < clippedToMs) {
      windows.push({
        dayKey,
        bucketFrom: clippedFromMs === fromMs ? from : iso(clippedFromMs),
        bucketTo: clippedToMs === toMs ? to : iso(clippedToMs),
      });
    }
    dayKey = nextDayKey(dayKey);
  }
  return windows;
}

/**
 * Completes a successful daily response with every Asia/Shanghai calendar day intersecting the
 * requested window. Existing fact-day buckets keep the server's clipped boundaries; missing days
 * receive zero-valued buckets from `forMissingDay`. Never call this for a failed response.
 */
export function completeDailyBuckets<T extends DailyBucketWindow>(
  daily: readonly T[],
  from: string,
  to: string,
  forMissingDay: (window: DailyBucketWindow) => T,
): T[] {
  const windows = businessDayWindows(from, to);
  if (windows.length === 0) {
    return [...daily];
  }
  const byDay = new Map<string, T>();
  for (const bucket of daily) {
    const date = parsed(bucket.bucketFrom);
    if (!date) continue;
    const key = dayKeyOf(date);
    if (!byDay.has(key)) {
      byDay.set(key, bucket);
    }
  }
  return windows.map((window) => {
    const existing = byDay.get(window.dayKey);
    return existing ?? forMissingDay({ bucketFrom: window.bucketFrom, bucketTo: window.bucketTo });
  });
}

/** Axis label of one bucket in Beijing time. Partial buckets are marked by the chart. */
export function beijingDayText(value: string): string {
  const date = parsed(value);
  if (!date) {
    return "—";
  }
  const parts = partsOf(date, dayLabelFormat);
  return `${parts.month}-${parts.day}`;
}

/** Renders an API timestamp in Beijing time; callers label the surrounding context as Beijing. */
export function beijingTimestampText(value: string): string {
  const date = parsed(value);
  if (!date) {
    return "—";
  }
  const parts = partsOf(date, timestampFormat);
  return `${parts.year}-${parts.month}-${parts.day} ${parts.hour}:${parts.minute}`;
}

function isBusinessMidnight(date: Date): boolean {
  const shifted = date.getTime() + businessOffsetMs;
  return ((shifted % dayMs) + dayMs) % dayMs === 0;
}

/**
 * A bucket is a whole Asia/Shanghai day only when both ends are local midnight. The first and
 * last bucket of a window are usually partial and must not be drawn as full days.
 */
export function isPartialDayBucket(bucketFrom: string, bucketTo: string): boolean {
  const from = parsed(bucketFrom);
  const to = parsed(bucketTo);
  if (!from || !to) {
    return false;
  }
  return !isBusinessMidnight(from) || !isBusinessMidnight(to);
}
