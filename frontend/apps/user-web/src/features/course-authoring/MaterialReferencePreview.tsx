import { useEffect, useState } from "react";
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
      {reference.displayMode === "IMAGE" && (
        <ImagePreview key={url} url={url} fileName={fileName} />
      )}
      {reference.displayMode === "PDF" && <PdfPreview key={url} url={url} fileName={fileName} />}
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

type PreviewProps = { url: string; fileName?: string };

function PreviewError() {
  return (
    <p className="markdown-material-error" role="alert">
      无法预览此资料。请确认你有权查看该版本，或稍后重试。
    </p>
  );
}

function ImagePreview({ url, fileName }: PreviewProps) {
  const [failed, setFailed] = useState(false);
  return failed ? (
    <PreviewError />
  ) : (
    <img
      className="markdown-material-image"
      src={url}
      alt={fileName ?? "资料图片预览"}
      loading="lazy"
      referrerPolicy="no-referrer"
      onError={() => setFailed(true)}
    />
  );
}

function PdfPreview({ url, fileName }: PreviewProps) {
  const [source, setSource] = useState<string | null>();
  useEffect(() => {
    const controller = new AbortController();
    const { signal } = controller;
    let objectUrl: string | undefined;
    // An iframe renders API errors as documents. Only give it a verified PDF response.
    async function load() {
      const response = await fetch(url, { signal, referrerPolicy: "no-referrer" });
      if (
        !response.ok ||
        response.headers.get("content-type")?.split(";")[0]?.trim() !== "application/pdf"
      ) {
        throw new Error("PDF unavailable");
      }
      const pdf = await response.blob();
      if ((await pdf.slice(0, 5).text()) !== "%PDF-") throw new Error("Invalid PDF");
      if (signal.aborted) return;
      objectUrl = URL.createObjectURL(pdf);
      setSource(objectUrl);
    }
    void load().catch(() => {
      if (!signal.aborted) setSource(null);
    });
    return () => {
      controller.abort();
      if (objectUrl) URL.revokeObjectURL(objectUrl);
    };
  }, [url]);

  if (source === null) return <PreviewError />;
  if (!source) return <p className="muted">正在加载 PDF…</p>;
  return (
    <>
      <iframe
        className="markdown-material-pdf"
        src={source}
        title={fileName ? `PDF 预览：${fileName}` : "PDF 资料预览"}
        referrerPolicy="no-referrer"
      />
      <a
        className="markdown-material-download"
        href={source}
        target="_blank"
        rel="noopener noreferrer"
      >
        在新窗口打开 PDF
      </a>
    </>
  );
}
