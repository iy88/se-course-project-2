import { useEffect, useRef, useState } from "react";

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

export function PdfFrame({
  url,
  title,
  className,
}: {
  url: string;
  title: string;
  className: string;
}) {
  const [revision, setRevision] = useState(0);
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
  }, [url, revision]);

  if (source === null)
    return (
      <div role="alert" className="markdown-material-error">
        无法预览此资料。请确认你有权查看该版本，或稍后重试。{" "}
        <button
          type="button"
          className="link-button"
          onClick={() => {
            setSource(undefined);
            setRevision((x) => x + 1);
          }}
        >
          重新加载 PDF
        </button>
      </div>
    );
  if (!source)
    return (
      <p ref={placeholder} className="muted">
        正在加载 PDF…
      </p>
    );
  return <iframe className={className} src={source} title={title} referrerPolicy="no-referrer" />;
}

export function OpenPdfButton({ url }: { url: string }) {
  const pending = useRef<AbortController | null>(null);
  const [error, setError] = useState("");
  const [opening, setOpening] = useState(false);
  useEffect(() => () => pending.current?.abort(), []);

  async function openPdf() {
    // Reserve the tab during the user gesture, then reauthorize the selected file.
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
