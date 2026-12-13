import type { SectionMaterialReference } from "./api";

const materialLabels: Record<SectionMaterialReference["displayMode"], string> = {
  IMAGE: "图片",
  PDF: "PDF",
  DOWNLOAD: "下载",
};

/** Reference cards stay inactive this slice: the renderer and material opening live in 01/02. */
export function materialLabel(displayMode: SectionMaterialReference["displayMode"]): string {
  return materialLabels[displayMode];
}
