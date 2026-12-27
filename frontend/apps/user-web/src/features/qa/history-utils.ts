import type { QaOrigin, QaSessionListItem } from "./types";

const dayFormatter = new Intl.DateTimeFormat("en-CA", {
  timeZone: "Asia/Shanghai",
  year: "numeric",
  month: "2-digit",
  day: "2-digit",
});

export const historyTimeFormatter = new Intl.DateTimeFormat("zh-CN", {
  timeZone: "Asia/Shanghai",
  hour: "2-digit",
  minute: "2-digit",
  hour12: false,
});

function dayKey(value: number | Date): string {
  const date = typeof value === "number" ? new Date(value) : value;
  return Number.isNaN(date.getTime()) ? "" : dayFormatter.format(date);
}

export function originLabel(origin: QaOrigin): string {
  if (origin.type === "COURSE") return origin.titleSnapshots?.courseTitle || "课程问答";
  if (origin.type === "SECTION") {
    return origin.titleSnapshots?.sectionTitle || origin.titleSnapshots?.courseTitle || "章节问答";
  }
  if (origin.type === "PRACTICE") {
    const label =
      origin.titleSnapshots?.sectionTitle || origin.titleSnapshots?.courseTitle || "练习问答";
    return (
      label + (origin.questionIndex == null ? " · 整卷" : ` · 第 ${origin.questionIndex + 1} 题`)
    );
  }
  if (origin.type === "MATERIAL") return origin.titleSnapshots?.materialTitle || "资料问答";
  return "直接提问";
}

export type HistoryGroup = { label: string; items: QaSessionListItem[] };

export function groupSessions(items: readonly QaSessionListItem[]): HistoryGroup[] {
  const today = dayKey(Date.now());
  const yesterday = dayKey(Date.now() - 24 * 60 * 60 * 1000);
  const groups: HistoryGroup[] = [
    { label: "今天", items: [] },
    { label: "昨天", items: [] },
    { label: "更早", items: [] },
  ];
  for (const item of items) {
    const key = dayKey(new Date(item.lastActivityAt).getTime());
    if (key === today) groups[0]!.items.push(item);
    else if (key === yesterday) groups[1]!.items.push(item);
    else groups[2]!.items.push(item);
  }
  return groups.filter((group) => group.items.length > 0);
}

export function flattenHistory(
  pages: readonly { items: QaSessionListItem[]; total: number }[] | undefined,
) {
  const seen = new Set<string>();
  const items: QaSessionListItem[] = [];
  let total = 0;
  for (const page of pages ?? []) {
    total = page.total;
    for (const item of page.items) {
      if (seen.has(item.sessionId)) continue;
      seen.add(item.sessionId);
      items.push(item);
    }
  }
  return { items, total };
}
