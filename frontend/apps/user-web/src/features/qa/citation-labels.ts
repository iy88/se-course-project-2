import type { QaCitationView } from "@project2/api-client";

export function citationAvailabilityLabel(availability: QaCitationView["availability"]): string {
  if (availability === "AVAILABLE") return "可打开";
  if (availability === "UNAVAILABLE") return "已不可打开";
  return "暂时无法确认";
}

export function citationDisplayTitle(citation: QaCitationView): string {
  return citation.titleSnapshot?.trim() || "未命名资料";
}

export function citationDisplayFile(citation: QaCitationView): string {
  return citation.fileNameSnapshot?.trim() || "文件未知";
}
