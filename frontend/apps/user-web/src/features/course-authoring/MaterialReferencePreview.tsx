import { useState } from "react";
import type { SectionMaterialReference } from "./api";

const displayModeLabels: Record<SectionMaterialReference["displayMode"], string> = {
  IMAGE: "图片",
  PDF: "PDF",
  DOWNLOAD: "下载",
};

function previewPath(
  courseId: string,
  sectionId: string,
  referenceId: string,
  contentId: string,
  draftRevision: number,
): string {
  const base = `/api/v1/courses/${encodeURIComponent(courseId)}/draft/sections/${encodeURIComponent(
    sectionId,
  )}/references/${encodeURIComponent(referenceId)}/preview`;
  return `${base}?contentId=${encodeURIComponent(contentId)}&draftRevision=${draftRevision}`;
}

function MaterialCardHeader({
  reference,
  fileName,
}: {
  reference: SectionMaterialReference;
  fileName?: string;
}) {
  return (
    <div className="markdown-material-card-header">
      <span className="markdown-material-badge">{displayModeLabels[reference.displayMode]}</span>
      <strong>{fileName ?? `资料引用 ${reference.referenceId.slice(0, 8)}`}</strong>
      <span className="muted">文件 {reference.logicalFileId.slice(0, 8)}</span>
    </div>
  );
}

export function MaterialReferencePreview({
  courseId,
  sectionId,
  contentId,
  draftRevision,
  reference,
  persisted,
  fileName,
}: {
  courseId: string;
  sectionId: string;
  contentId: string;
  draftRevision: number;
  reference: SectionMaterialReference;
  persisted: boolean;
  fileName?: string;
}) {
  const [failed, setFailed] = useState(false);
  if (!persisted || draftRevision < 1) {
    return (
      <div className="markdown-material-card" data-reference-id={reference.referenceId}>
        <MaterialCardHeader reference={reference} fileName={fileName} />
        <p className="muted">保存小节正文后可预览或打开资料。</p>
      </div>
    );
  }
  const url = previewPath(courseId, sectionId, reference.referenceId, contentId, draftRevision);
  return (
    <div className="markdown-material-card" data-reference-id={reference.referenceId}>
      <MaterialCardHeader reference={reference} fileName={fileName} />
      {reference.displayMode === "IMAGE" ? (
        failed ? (
          <p className="markdown-material-error" role="alert">
            资料嵌入失败：无法加载图片预览，请检查资料是否可用或稍后重试。
          </p>
        ) : (
          <img
            className="markdown-material-image"
            src={url}
            alt={fileName ?? "资料图片预览"}
            loading="lazy"
            referrerPolicy="no-referrer"
            onError={() => setFailed(true)}
          />
        )
      ) : null}
      {reference.displayMode === "PDF" ? (
        <>
          <iframe
            className="markdown-material-pdf"
            src={url}
            title={fileName ? `PDF 预览：${fileName}` : "PDF 资料预览"}
            referrerPolicy="no-referrer"
          />
          <a
            className="markdown-material-download"
            href={url}
            target="_blank"
            rel="noopener noreferrer"
          >
            在新窗口打开 PDF
          </a>
        </>
      ) : null}
      {reference.displayMode === "DOWNLOAD" ? (
        <a
          className="markdown-material-download"
          href={url}
          download={fileName ?? true}
          rel="noopener noreferrer"
        >
          下载资料
        </a>
      ) : null}
    </div>
  );
}
