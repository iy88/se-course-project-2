import { ApiError } from "@project2/api-client";

const errorMessages: Record<string, string> = {
  ATTACHMENT_TOO_LARGE: "附件超过单文件大小限制。",
  ATTACHMENT_COUNT_EXCEEDED: "附件数量已达上限。",
  ATTACHMENT_TYPE_NOT_ALLOWED: "不支持该附件类型。",
  ATTACHMENT_MISSING: "附件原件缺失，请重新上传。",
  ATTACHMENT_EXPIRED: "附件已过期，请重新上传。",
  ATTACHMENT_NOT_AVAILABLE: "附件已不可用，请重新上传。",
  SESSION_ARCHIVED: "会话已归档，不能继续上传附件。",
  UPLOAD_NOT_CONFIRMED: "附件尚未确认，请重试。",
  UPLOAD_NOT_FOUND: "附件上传未完成，请重试。",
  UPLOAD_MISMATCH: "附件内容与声明不一致，请重新选择文件。",
  STORAGE_UNAVAILABLE: "存储服务暂不可用，请稍后重试。",
  DEPENDENCY_UNAVAILABLE: "附件服务暂不可用，请稍后重试。",
  SOURCE_UNAVAILABLE: "资料已不可打开，引用仍然保留。",
};

export function componentErrorMessage(error: unknown): string {
  if (error instanceof ApiError) {
    return errorMessages[error.code] ?? error.message ?? "操作失败，请重试。";
  }
  if (error instanceof Error && error.message.trim() !== "") {
    return error.message;
  }
  return "操作失败，请重试。";
}

export function formatFileSize(bytes: number): string {
  if (!Number.isFinite(bytes) || bytes <= 0) return "0 B";
  if (bytes < 1024) return `${bytes} B`;
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`;
  return `${(bytes / (1024 * 1024)).toFixed(1)} MB`;
}

export const attachmentLabels = {
  pdf: "PDF",
  word: "Word",
  slides: "PowerPoint",
  sheet: "Excel",
  csv: "CSV",
  markdown: "Markdown",
  text: "文本",
  image: "图片",
  file: "文件",
};

export type AttachmentKind = keyof typeof attachmentLabels;

export function attachmentKind(mediaType: string): AttachmentKind {
  const lower = mediaType.toLowerCase();
  if (lower === "application/pdf") return "pdf";
  if (lower.includes("word")) return "word";
  if (lower.includes("presentation") || lower.includes("powerpoint")) return "slides";
  if (lower.includes("spreadsheet") || lower.includes("excel")) return "sheet";
  if (lower === "text/csv") return "csv";
  if (lower === "text/markdown") return "markdown";
  if (lower.startsWith("image/")) return "image";
  if (lower.startsWith("text/")) return "text";
  return "file";
}

export function formatExpiry(expiresAt: string): string {
  const date = new Date(expiresAt);
  if (Number.isNaN(date.getTime())) return expiresAt;
  return date.toLocaleString("zh-CN", {
    month: "2-digit",
    day: "2-digit",
    hour: "2-digit",
    minute: "2-digit",
    hour12: false,
  });
}
