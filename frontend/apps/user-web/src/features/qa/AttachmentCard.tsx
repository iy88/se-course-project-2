import { useEffect, useState } from "react";
import type { AttachmentCardProps } from "@project2/api-client";
import { qaAttachmentOpenHref } from "@project2/api-client";
import { AttachmentIcon, CloseIcon } from "./icons";
import {
  attachmentKind,
  attachmentLabels,
  formatExpiry,
  formatFileSize,
} from "./qa-component-utils";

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

function AttachmentName({
  attachment,
  href,
  expiryHint,
  onOpen,
}: Pick<AttachmentCardProps, "attachment" | "onOpen"> & { href?: string; expiryHint?: string }) {
  const { filename } = attachment;
  const props = {
    className: "qa-attachment-card-name",
    title: expiryHint ? `${filename} · ${expiryHint}` : filename,
    "aria-description": expiryHint,
    "aria-label": `打开附件 ${filename}`,
  };
  if (href) {
    return (
      <a
        {...props}
        href={href}
        target="_blank"
        rel="noopener noreferrer"
        onClick={(event) => {
          if (onOpen) {
            event.preventDefault();
            onOpen(attachment);
          }
        }}
      >
        {filename}
      </a>
    );
  }
  if (onOpen) {
    return (
      <button {...props} type="button" onClick={() => onOpen(attachment)}>
        {filename}
      </button>
    );
  }
  return (
    <span className="qa-attachment-card-name" title={filename}>
      {filename}
    </span>
  );
}

function AttachmentMeta({
  attachment,
  expired,
  expiry,
}: Pick<AttachmentCardProps, "attachment"> & { expired: boolean; expiry?: string }) {
  const kind = attachmentKind(attachment.mediaType);
  const missing = attachment.availability === "MISSING";
  const unavailable = missing || expired;
  return (
    <p className="qa-attachment-card-meta">
      <span>{attachmentLabels[kind]}</span>
      <span aria-hidden="true">·</span>
      <span>{formatFileSize(attachment.sizeBytes)}</span>
      {unavailable || expiry ? <span aria-hidden="true">·</span> : null}
      {unavailable ? (
        <span className="qa-attachment-status">{missing ? "原件缺失" : "文件已过期"}</span>
      ) : expiry ? (
        <span title={attachment.expiresAt ?? undefined}>{expiry}</span>
      ) : null}
    </p>
  );
}

/**
 * One confirmed temporary attachment. Expiry is enforced locally at the frozen deadline and
 * the server remains authoritative for 410/503 outcomes.
 */
export function AttachmentCard({ sessionId, attachment, onOpen, onRemove }: AttachmentCardProps) {
  const [failedPreviewHref, setFailedPreviewHref] = useState<string>();
  const kind = attachmentKind(attachment.mediaType);
  const missing = attachment.availability === "MISSING";
  const expired = useExpired(attachment.expiresAt, attachment.availability === "EXPIRED");
  const unavailable = expired || missing;
  const expiry =
    !unavailable && attachment.expiresAt
      ? `有效期至 ${formatExpiry(attachment.expiresAt)}`
      : undefined;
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
      title={onRemove ? expiry : undefined}
      data-attachment-available={!unavailable}
    >
      <div className="qa-attachment-card-icon" data-kind={kind} aria-hidden="true">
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
          <AttachmentIcon kind={kind} />
        )}
      </div>
      <div className="qa-attachment-card-body">
        <AttachmentName
          attachment={attachment}
          href={href}
          expiryHint={onRemove ? expiry : undefined}
          onOpen={unavailable ? undefined : onOpen}
        />
        <AttachmentMeta
          attachment={attachment}
          expired={expired}
          expiry={onRemove ? undefined : expiry}
        />
      </div>
      {onRemove ? (
        <button
          type="button"
          className="qa-attachment-remove"
          aria-label={`移除附件 ${attachment.filename}`}
          title="移除附件"
          onClick={() => onRemove(attachment)}
        >
          <CloseIcon />
        </button>
      ) : null}
    </article>
  );
}
