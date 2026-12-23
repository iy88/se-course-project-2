import { sectionReferenceHref } from "@project2/api-client";
import { useEffect, useRef, useState, type ReactNode, type SyntheticEvent } from "react";
import type { SectionMaterialReference } from "../../reading/api";
import { materialLabel } from "../../reading/labels";
import { ReadingFeedbackButton } from "./ReadingHeader";
import { QaEntryButton } from "../../features/qa/QaEntryLink";

const denialMessages: Record<string, string> = {
  AUTHENTICATION_REQUIRED: "登录状态已失效，请重新登录后再打开资料。",
  COURSE_CONTENT_CHANGED: "内容版本已更新，请刷新版本后重试。",
  MATERIAL_NOT_FOUND: "资料不存在或当前不可访问。",
  MATERIAL_NOT_PUBLIC: "资料暂不可访问。",
  MATERIAL_OFF_SHELF: "资料已撤下，无法打开。",
  MATERIAL_VERSION_SUPERSEDED: "资料版本已更新，请刷新页面后重试。",
  DEPENDENCY_UNAVAILABLE: "资料存储暂不可用，请稍后重试。",
};

function denialMessage(code: string | undefined): string {
  return (
    (code !== undefined ? denialMessages[code] : undefined) ?? "资料暂时无法打开，请稍后重试。"
  );
}

function errorCodeFromHtml(text: string): string | undefined {
  try {
    const parsed: unknown = JSON.parse(text);
    if (
      typeof parsed === "object" &&
      parsed !== null &&
      "code" in parsed &&
      typeof parsed.code === "string"
    ) {
      return parsed.code;
    }
  } catch {
    return undefined;
  }
  return undefined;
}

type Props = {
  courseId: string;
  sectionId: string;
  contentId: string;
  reference: SectionMaterialReference;
  /** Only an access-confirmed section may issue the same-origin opening request. */
  ready: boolean;
  /** Opens the shared FB-01 form for the exact material version bound to this reference. */
  onFeedback?: (versionId: string, visitId: string) => void;
};

function ReferencePlaceholder({
  reference,
  label,
}: {
  reference: SectionMaterialReference;
  label: string;
}) {
  return (
    <div
      className="reading-reference-card is-placeholder"
      data-reference-state="placeholder"
      data-display-mode={reference.displayMode}
      data-reference-id={reference.referenceId}
    >
      <span className="reading-reference-label">{label}</span>
      <span className="reading-reference-placeholder-text">资料加载中，暂不可用。</span>
    </div>
  );
}

function ReferenceFailure({
  reference,
  message,
  onRetry,
}: {
  reference: SectionMaterialReference;
  message: string;
  onRetry: () => void;
}) {
  return (
    <div
      className="reading-reference-card is-denied"
      data-reference-state="denied"
      data-display-mode={reference.displayMode}
      data-reference-id={reference.referenceId}
      role="alert"
    >
      <p className="reading-reference-error">{message}</p>
      <button type="button" className="button button-sm" onClick={onRetry}>
        重试
      </button>
    </div>
  );
}

function ReferenceActions({
  courseId,
  sectionId,
  versionId,
  onFeedback,
  downloadHref,
}: {
  courseId: string;
  sectionId: string;
  versionId?: string;
  onFeedback?: () => void;
  downloadHref?: string;
}) {
  if (!versionId && !downloadHref) return null;
  return (
    <div className="reading-actions">
      {downloadHref ? (
        <a
          href={downloadHref}
          target="_blank"
          rel="noopener noreferrer"
          className="reading-action reading-reference-open"
          aria-label="打开资料（下载）"
        >
          <svg viewBox="0 0 24 24" aria-hidden="true">
            <path d="M12 3v12m-5-5 5 5 5-5M4 15v4a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2v-4" />
          </svg>
        </a>
      ) : null}
      {versionId ? (
        <QaEntryButton courseId={courseId} sectionId={sectionId} materialVersionId={versionId} />
      ) : null}
      {onFeedback ? <ReadingFeedbackButton label="反馈资料内容" onClick={onFeedback} /> : null}
    </div>
  );
}

function ImageReference({
  reference,
  label,
  href,
  attempt,
  onError,
  actions,
}: {
  reference: SectionMaterialReference;
  label: string;
  href: string;
  attempt: number;
  onError: () => void;
  actions: ReactNode;
}) {
  return (
    <figure
      className="reading-reference-figure"
      data-reference-state="ready"
      data-display-mode={reference.displayMode}
      data-reference-id={reference.referenceId}
    >
      <img
        key={attempt}
        className="reading-reference-image"
        src={href}
        alt={`资料图片：${label}`}
        onError={onError}
      />
      {actions}
    </figure>
  );
}

function pdfFrameFailure(event: SyntheticEvent<HTMLIFrameElement>): string | undefined {
  try {
    const text = event.currentTarget.contentDocument?.body?.textContent?.trim() ?? "";
    if (!text.startsWith("{")) return undefined;
    const code = errorCodeFromHtml(text);
    return code === undefined ? undefined : denialMessage(code);
  } catch {
    // A cross-origin OSS document is expected after the same-origin redirect succeeds.
    return undefined;
  }
}

function PdfReference({
  reference,
  label,
  href,
  attempt,
  onFailure,
  actions,
}: {
  reference: SectionMaterialReference;
  label: string;
  href: string;
  attempt: number;
  onFailure: (message: string) => void;
  actions: ReactNode;
}) {
  const inspectFrame = (event: SyntheticEvent<HTMLIFrameElement>) => {
    const failure = pdfFrameFailure(event);
    if (failure !== undefined) onFailure(failure);
  };
  return (
    <figure
      className="reading-reference-figure"
      data-reference-state="ready"
      data-display-mode={reference.displayMode}
      data-reference-id={reference.referenceId}
    >
      <iframe
        key={attempt}
        className="reading-reference-frame"
        src={href}
        title={`资料 PDF：${label}`}
        onLoad={inspectFrame}
        onError={() => onFailure(denialMessage(undefined))}
      />
      {actions}
    </figure>
  );
}

function DownloadReference({
  reference,
  title,
  actions,
}: {
  reference: SectionMaterialReference;
  title: string;
  actions: ReactNode;
}) {
  return (
    <div
      className="reading-reference-card is-download"
      data-reference-state="ready"
      data-display-mode={reference.displayMode}
      data-reference-id={reference.referenceId}
    >
      <span className="reading-reference-label">{title}</span>
      {actions}
    </div>
  );
}

/**
 * One controlled material reference. During optimistic display it is only a placeholder with no
 * href or source; after the section access confirmation it points at the formal same-origin open
 * route and reuses the visit id for a retry of the same open.
 */
export function MaterialReference({
  courseId,
  sectionId,
  contentId,
  reference,
  ready,
  onFeedback,
}: Props) {
  const label = materialLabel(reference.displayMode);
  const contextKey = reference.materialVersionId
    ? `${courseId}:${sectionId}:${contentId}:${reference.referenceId}:${reference.materialVersionId}`
    : `${courseId}:${sectionId}:${contentId}:${reference.referenceId}`;
  const visitRef = useRef<{ key: string; visitId: string } | undefined>(undefined);
  if (visitRef.current?.key !== contextKey) {
    visitRef.current = { key: contextKey, visitId: crypto.randomUUID() };
  }
  const visitId = visitRef.current.visitId;
  const versionId = reference.materialVersionId;
  const startFeedback = onFeedback && versionId ? () => onFeedback(versionId, visitId) : undefined;
  const [attempt, setAttempt] = useState(0);
  const [failure, setFailure] = useState<string | undefined>(undefined);

  useEffect(() => {
    setAttempt(0);
    setFailure(undefined);
  }, [contextKey, ready]);

  if (!ready) {
    return <ReferencePlaceholder reference={reference} label={label} />;
  }

  // The formal section-reference open route is implemented by slices 01/02; the shared helper
  // builds the same-origin URL only after the section access recheck has succeeded.
  const href = sectionReferenceHref(
    {
      courseId,
      contentId,
      sectionId,
      referenceId: reference.referenceId,
      materialVersionId: reference.materialVersionId,
    },
    visitId,
  );
  const retry = () => {
    setFailure(undefined);
    setAttempt((current) => current + 1);
  };

  if (failure !== undefined) {
    return <ReferenceFailure reference={reference} message={failure} onRetry={retry} />;
  }

  const actions = (
    <ReferenceActions
      courseId={courseId}
      sectionId={sectionId}
      versionId={versionId}
      onFeedback={startFeedback}
      downloadHref={reference.displayMode === "DOWNLOAD" ? href : undefined}
    />
  );

  if (reference.displayMode === "IMAGE") {
    return (
      <ImageReference
        reference={reference}
        label={label}
        href={href}
        attempt={attempt}
        onError={() => setFailure("资料暂时无法打开，可能已撤下或当前版本已更新。")}
        actions={actions}
      />
    );
  }

  if (reference.displayMode === "PDF") {
    return (
      <PdfReference
        reference={reference}
        label={label}
        href={href}
        attempt={attempt}
        onFailure={setFailure}
        actions={actions}
      />
    );
  }

  return (
    <DownloadReference
      reference={reference}
      title={reference.materialName?.trim() || label}
      actions={actions}
    />
  );
}
