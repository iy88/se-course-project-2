import type { AttachmentCardProps } from "../../../src/features/qa/component-types";
import { formatFileSize } from "../../../src/features/qa/format";

export function DefaultAttachmentCard({ attachment, onOpen, onRemove }: AttachmentCardProps) {
  const expired = attachment.availability === "EXPIRED";
  return (
    <div className={`qa-attachment-card${expired ? " is-expired" : ""}`}>
      <div className="qa-attachment-meta">
        <strong className="qa-attachment-name">{attachment.filename}</strong>
        <span className="muted">
          {attachment.mediaType} · {formatFileSize(attachment.sizeBytes)}
        </span>
        {expired ? <span className="qa-expired-tag">文件已过期</span> : null}
      </div>
      <div className="qa-attachment-actions">
        {onOpen ? (
          <button
            type="button"
            className="button button-secondary button-sm"
            disabled={expired}
            onClick={() => onOpen(attachment)}
          >
            打开
          </button>
        ) : null}
        {onRemove ? (
          <button
            type="button"
            className="button button-secondary button-sm"
            onClick={() => onRemove(attachment)}
          >
            移除
          </button>
        ) : null}
      </div>
    </div>
  );
}
