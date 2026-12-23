import type { QaCitationView } from "@project2/api-client";

export function citationAvailabilityLabel(availability: QaCitationView["availability"]): string {
  if (availability === "AVAILABLE") return "可打开";
  if (availability === "UNAVAILABLE") return "已不可打开";
  return "暂时无法确认";
}

export function citationDisplayTitle(citation: {
  titleSnapshot: string | null;
  fileNameSnapshot: string | null;
  locators: QaCitationView["locators"];
}): string {
  const title = citation.titleSnapshot?.trim() ?? "";
  // Indexed material titles may start with the exact locator of the source block.
  const ref = citation.locators.find(({ unitRef }) => title.startsWith(unitRef + " "))?.unitRef;
  const name = ref ? title.slice(ref.length).trim() : title;
  return name || citation.fileNameSnapshot?.trim() || "未命名资料";
}

export function citationDisplayFile(citation: QaCitationView): string {
  return citation.fileNameSnapshot?.trim() || "文件未知";
}
