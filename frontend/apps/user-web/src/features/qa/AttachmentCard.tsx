import type { AttachmentCardProps } from "@project2/api-client";
import { qaAttachmentOpenHref } from "@project2/api-client";
import { formatExpiry, formatFileSize, mediaLabel } from "./qa-component-utils";

/**
 * One confirmed temporary attachment. Opening uses the shared same-origin route; expired
 * attachments remain visible as history but cannot be opened again.
 */
export function AttachmentCard({ sessionId, attachment, onOpen, onRemove }: AttachmentCardProps) {
  const expired = attachment.availability === "EXPIRED";
  const href =
    !expired && sessionId
      ? qaAttachmentOpenHref({ sessionId, attachmentId: attachment.attachmentId })
      : undefined;

  return (
    <article
      className={`qa-attachment-card${expired ? " is-expired" : ""}`}
      aria-label={`附件 ${attachment.filename}`}
      data-attachment-available={!expired}
    >
      <div className="qa-attachment-card-icon" aria-hidden="true">
        {mediaLabel(attachment.mediaType)}
      </div>
      <div className="qa-attachment-card-body">
        <p className="qa-attachment-card-name" title={attachment.filename}>
          {attachment.filename}
        </p>
        <p className="qa-attachment-card-meta">
          <span>{mediaLabel(attachment.mediaType)}</span>
          <span aria-hidden="true">·</span>
          <span>{formatFileSize(attachment.sizeBytes)}</span>
          <span aria-hidden="true">·</span>
          <span title={`有效期至 ${attachment.expiresAt}`}>
            {expired ? "文件已过期" : `有效期至 ${formatExpiry(attachment.expiresAt)}`}
          </span>
        </p>
      </div>
      <div className="qa-attachment-card-actions">
        {expired ? (
          <span className="qa-attachment-status is-expired">已过期</span>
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
