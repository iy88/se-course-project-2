import type { SectionMaterialReference } from "./api";

const materialLabels: Record<SectionMaterialReference["displayMode"], string> = {
  IMAGE: "图片",
  PDF: "PDF",
  DOWNLOAD: "下载",
};

/** Display-mode wording shared by the renderer and the authorized opening card. */
export function materialLabel(displayMode: SectionMaterialReference["displayMode"]): string {
  return materialLabels[displayMode];
}
