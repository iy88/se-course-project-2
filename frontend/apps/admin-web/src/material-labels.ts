import type { components } from "@project2/api-client";

type MaterialVersionStatus = components["schemas"]["MaterialVersionStatus"];
type MaterialUploadState = components["schemas"]["MaterialUploadState"];
type MaterialExtractionState = components["schemas"]["MaterialExtractionState"];
type TakedownStatus = components["schemas"]["MaterialTakedownView"]["status"];

/**
 * Operator-facing wording for the values the API carries. Requests keep the published enum names;
 * only what the operator reads is translated.
 */
export const versionStatusLabels: Record<MaterialVersionStatus, string> = {
  EDITING: "编辑中",
  PENDING_REVIEW: "待审核",
  APPROVED_PENDING_PUBLICATION: "已通过待发布",
  PUBLICATION_FAILED: "发布失败，可重试",
  PUBLICATION_INVALIDATED: "发布已失效，需重新送审",
  AVAILABLE: "当前可用",
  REJECTED: "已驳回",
  WITHDRAWN: "已撤回",
  SUPERSEDED: "已被后续版本替代",
  OFF_SHELF: "已撤下",
};

export const uploadStateLabels: Record<MaterialUploadState, string> = {
  ISSUED: "待确认",
  CONFIRMED: "已确认",
  REPLACED: "已替换",
  REMOVED: "已移除",
  FAILED: "上传失败",
};

export const extractionStateLabels: Record<MaterialExtractionState, string> = {
  WAITING: "排队等待提取",
  RUNNING: "正在提取",
  READY: "提取完成，可审核",
  FAILED: "提取失败",
};

export const takedownStatusLabels: Record<TakedownStatus, string> = {
  OPEN: "待处理",
  APPROVED: "已批准",
  REJECTED: "已驳回",
  WITHDRAWN: "已撤回",
};

export const decisionLabels = { APPROVE: "通过", REJECT: "驳回" } as const;

export function formatFileSize(bytes: number): string {
  if (bytes < 1024) return `${bytes} B`;
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`;
  return `${(bytes / 1024 / 1024).toFixed(1)} MB`;
}

/** Shortens a resource ID for a table cell; the full value stays available in the title. */
export function shortId(value: string | null | undefined): string {
  return value ? value.slice(0, 8) : "—";
}

/** Strips the extension so a material name reads like a title rather than a file name. */
export function fileStem(fileName: string): string {
  const dot = fileName.lastIndexOf(".");
  return dot > 0 ? fileName.slice(0, dot) : fileName;
}
