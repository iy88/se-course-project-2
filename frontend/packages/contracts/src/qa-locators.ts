import type { QaLocatorView } from "./qa-composition";

export function formatQaLocatorUnitRef(unitRef: string): string {
  const value = unitRef.trim();
  const page = /(?:^|\/)(?:p|page)=([0-9]+)$/iu.exec(value);
  if (page) return `第 ${page[1]} 页`;
  const paragraph = /(?:^|\/)paragraph=([0-9]+)$/iu.exec(value);
  if (paragraph) return `第 ${paragraph[1]} 段`;
  const slide = /(?:^|\/)slide=([0-9]+)$/iu.exec(value);
  if (slide) return `第 ${slide[1]} 张幻灯片`;
  const cell = /(?:^|\/)sheet=([^&]+)&cell=(.+)$/iu.exec(value);
  if (cell) return `工作表 ${cell[1]} · 单元格 ${cell[2]}`;
  const sheet = /(?:^|\/)sheet=([0-9]+)$/iu.exec(value);
  if (sheet) return `工作表 ${sheet[1]}`;
  if (value.startsWith("file=")) return "全文";
  return value || "未记录定位信息";
}

export function formatQaLocatorText(locators: readonly QaLocatorView[] | null | undefined): string {
  const first = locators?.[0];
  if (!first) return "未记录定位信息";
  const hasRange =
    first.start !== null &&
    first.start !== undefined &&
    first.end !== null &&
    first.end !== undefined;
  const range = hasRange ? `（第 ${first.start}–${first.end} 字）` : "";
  const extra = (locators?.length ?? 0) > 1 ? ` 等 ${locators!.length} 处` : "";
  return `${formatQaLocatorUnitRef(first.unitRef)}${range}${extra}`;
}
