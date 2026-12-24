import { useEffect, useRef, useState } from "react";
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

// Check the signature without buffering the document. The native viewer handles subsequent ranges.
async function resolvePdf(url: string, signal: AbortSignal) {
  const response = await fetch(url, {
    cache: "no-store",
    headers: { Range: "bytes=0-4" },
    signal,
    referrerPolicy: "no-referrer",
  });
  if (
    response.status !== 206 ||
    response.headers.get("content-type")?.split(";")[0]?.trim().toLowerCase() !==
      "application/pdf" ||
    response.headers.get("content-length") !== "5"
  ) {
    await response.body?.cancel();
    return null;
  }
  return (await response.text()) === "%PDF-" ? response.url : null;
}

function PdfPreview({ url, fileName }: PreviewProps) {
  const placeholder = useRef<HTMLParagraphElement>(null);
  const [source, setSource] = useState<string | null>();
  useEffect(() => {
    const target = placeholder.current;
    if (!target) return;
    const controller = new AbortController();
    const { signal } = controller;
    const observer = new IntersectionObserver((entries) => {
      if (signal.aborted || !entries.some((entry) => entry.isIntersecting)) return;
      observer.disconnect();
      void resolvePdf(url, signal)
        .catch(() => null)
        .then((result) => {
          if (!signal.aborted) setSource(result);
        });
    });
    observer.observe(target);
    return () => {
      controller.abort();
      observer.disconnect();
    };
  }, [url]);

  if (source === null) return <PreviewError />;
  if (!source)
    return (
      <p ref={placeholder} className="muted">
        正在加载 PDF…
      </p>
    );
  return (
    <>
      <iframe
        className="markdown-material-pdf"
        src={source}
        title={fileName ? `PDF 预览：${fileName}` : "PDF 资料预览"}
        referrerPolicy="no-referrer"
      />
      <OpenPdfButton url={url} />
    </>
  );
}

function OpenPdfButton({ url }: { url: string }) {
  const pending = useRef<AbortController | null>(null);
  const [error, setError] = useState("");
  const [opening, setOpening] = useState(false);
  useEffect(() => () => pending.current?.abort(), []);

  async function openPdf() {
    // Reserve the tab during the user gesture, then reauthorize the current draft.
    const tab = window.open("about:blank", "_blank");
    if (!tab) {
      setError("浏览器阻止了新窗口，请允许弹出窗口后重试。");
      return;
    }
    tab.opener = null;
    tab.document.title = "正在打开 PDF…";
    const controller = new AbortController();
    pending.current = controller;
    setOpening(true);
    setError("");
    try {
      const fresh = await resolvePdf(url, controller.signal);
      if (!fresh || controller.signal.aborted) throw new Error("PDF unavailable");
      if (!tab.closed) tab.location.replace(fresh);
    } catch {
      tab.close();
      if (!controller.signal.aborted) {
        setError("无法打开 PDF。请确认你仍有权查看该版本，或刷新页面后重试。");
      }
    } finally {
      pending.current = null;
      if (!controller.signal.aborted) setOpening(false);
    }
  }

  return (
    <>
      <button
        type="button"
        className="link-button markdown-material-download"
        disabled={opening}
        onClick={() => void openPdf()}
      >
        在新窗口打开 PDF
      </button>
      {error && (
        <p className="markdown-material-error" role="alert">
          {error}
        </p>
      )}
    </>
  );
}
