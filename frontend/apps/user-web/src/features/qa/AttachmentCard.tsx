import { useEffect, useState } from "react";
import type { AttachmentCardProps } from "@project2/api-client";
import { qaAttachmentOpenHref } from "@project2/api-client";
import { formatExpiry, formatFileSize, mediaLabel } from "./qa-component-utils";

function useExpired(expiresAt: string | null, serverExpired: boolean): boolean {
  const deadline = expiresAt ? Date.parse(expiresAt) : NaN;
  const [elapsed, setElapsed] = useState<number | null>(null);
  useEffect(() => {
    if (serverExpired || !Number.isFinite(deadline)) return;
    let timer: number;
    const check = () => {
      const remaining = deadline - Date.now();
      if (remaining <= 0) setElapsed(deadline);
      else timer = window.setTimeout(check, Math.min(remaining, 2_147_483_647));
    };
    check();
    return () => window.clearTimeout(timer);
  }, [deadline, serverExpired]);
  return serverExpired || elapsed === deadline || deadline <= Date.now();
}

function AttachmentExpiry({ expired, expiresAt }: { expired: boolean; expiresAt: string | null }) {
  if (!expired && !expiresAt) return null;
  return (
    <>
      <span aria-hidden="true">·</span>
      <span title={expired ? undefined : (expiresAt ?? undefined)}>
        {expired || !expiresAt ? "文件已过期" : `有效期至 ${formatExpiry(expiresAt)}`}
      </span>
    </>
  );
}

/**
 * One confirmed temporary attachment. Expiry is enforced locally at the frozen deadline and
 * the server remains authoritative for 410/503 outcomes.
 */
export function AttachmentCard({ sessionId, attachment, onOpen, onRemove }: AttachmentCardProps) {
  const [failedPreviewHref, setFailedPreviewHref] = useState<string>();
  const missing = attachment.availability === "MISSING";
  const expired = useExpired(attachment.expiresAt, attachment.availability === "EXPIRED");
  const unavailable = expired || missing;
  const href =
    !unavailable && sessionId
      ? qaAttachmentOpenHref({ sessionId, attachmentId: attachment.attachmentId })
      : undefined;
  const previewHref =
    href !== failedPreviewHref && attachment.mediaType.startsWith("image/") ? href : undefined;

  return (
    <article
      className={`qa-attachment-card${expired ? " is-expired" : ""}`}
      aria-label={`附件 ${attachment.filename}`}
      data-attachment-available={!unavailable}
    >
      <div className="qa-attachment-card-icon" aria-hidden="true">
        {previewHref ? (
          <img
            key={previewHref}
            src={previewHref}
            alt=""
            loading="lazy"
            decoding="async"
            referrerPolicy="no-referrer"
            onError={() => setFailedPreviewHref(previewHref)}
          />
        ) : (
          mediaLabel(attachment.mediaType)
        )}
      </div>
      <div className="qa-attachment-card-body">
        <p className="qa-attachment-card-name" title={attachment.filename}>
          {attachment.filename}
        </p>
        <p className="qa-attachment-card-meta">
          <span>{mediaLabel(attachment.mediaType)}</span>
          <span aria-hidden="true">·</span>
          <span>{formatFileSize(attachment.sizeBytes)}</span>
          {!missing && <AttachmentExpiry expired={expired} expiresAt={attachment.expiresAt} />}
        </p>
      </div>
      <div className="qa-attachment-card-actions">
        {unavailable ? (
          <span className="qa-attachment-status is-expired">{missing ? "原件缺失" : "已过期"}</span>
        ) : href ? (
          <a
            href={href}
            target="_blank"
            rel="noopener noreferrer"
            className="qa-attachment-open"
            aria-label={`打开附件 ${attachment.filename}`}
            onClick={(event) => {
              if (onOpen) {
                event.preventDefault();
                onOpen(attachment);
              }
            }}
          >
            打开
          </a>
        ) : (
          <button
            type="button"
            className="qa-attachment-open"
            disabled={!onOpen}
            onClick={() => onOpen?.(attachment)}
          >
            打开
          </button>
        )}
        {onRemove ? (
          <button
            type="button"
            className="qa-attachment-remove"
            aria-label={`移除附件 ${attachment.filename}`}
            onClick={() => onRemove(attachment)}
          >
            移除
          </button>
        ) : null}
      </div>
    </article>
  );
}
