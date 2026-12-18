import type { BrowseDay, BrowseCourseItem, BrowsePeriod, RecentBrowsingPage } from "./records";

export type BrowsePeriodGroup = {
  period: BrowsePeriod;
  days: BrowseDay[];
};

const PERIOD_ORDER: BrowsePeriod[] = ["TODAY", "YESTERDAY", "LAST_WEEK"];

export function browseItemKey(item: BrowseCourseItem): string {
  return item.courseId;
}

/** Appends pages by descending date and deduplicates items that share a date across page splits. */
export function mergeBrowsePages(pages: RecentBrowsingPage[]): BrowseDay[] {
  const byDate = new Map<
    string,
    { date: string; period: BrowsePeriod; items: BrowseCourseItem[]; seen: Set<string> }
  >();
  for (const page of pages) {
    for (const day of page.items) {
      let entry = byDate.get(day.date);
      if (!entry) {
        entry = { date: day.date, period: day.period, items: [], seen: new Set() };
        byDate.set(day.date, entry);
      }
      for (const item of day.items) {
        const key = browseItemKey(item);
        if (entry.seen.has(key)) continue;
        entry.seen.add(key);
        entry.items.push(item);
      }
    }
  }
  return [...byDate.values()]
    .sort((left, right) => right.date.localeCompare(left.date))
    .map(({ date, period, items }) => ({ date, period, items }));
}

export function groupBrowsePeriods(days: BrowseDay[]): BrowsePeriodGroup[] {
  const groups: BrowsePeriodGroup[] = [];
  for (const period of PERIOD_ORDER) {
    const matching = days.filter((day) => day.period === period);
    if (matching.length > 0) {
      groups.push({ period, days: matching });
    }
  }
  return groups;
}

export const browsePeriodLabels: Record<BrowsePeriod, string> = {
  TODAY: "今天",
  YESTERDAY: "昨天",
  LAST_WEEK: "近一周",
};

const localDateFormatter = new Intl.DateTimeFormat("zh-CN", {
  month: "short",
  day: "numeric",
  timeZone: "Asia/Shanghai",
});

export function formatBrowseDate(value: string): string {
  const parsed = new Date(`${value}T00:00:00+08:00`);
  return Number.isNaN(parsed.getTime()) ? value : localDateFormatter.format(parsed);
}
