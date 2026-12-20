import { useId, useRef, type ChangeEvent } from "react";
import type { AttachmentPickerProps } from "../../../src/features/qa/component-types";
import { formatFileSize } from "../../../src/features/qa/format";
import { PaperclipIcon } from "../../../src/features/qa/icons";
import type { QaAttachmentView } from "../../../src/features/qa/types";
import { useAttachmentUploads, type PendingUpload } from "./useAttachmentUploads";

function SelectedAttachments({
  value,
  disabled,
  onRemove,
}: {
  value: QaAttachmentView[];
  disabled: boolean;
  onRemove: (id: string) => void;
}) {
  if (value.length === 0) return null;
  return (
    <ul className="qa-selected-attachments" aria-label="已选附件">
      {value.map((attachment) => (
        <li key={attachment.attachmentId}>
          <span className="qa-attachment-name">{attachment.filename}</span>
          <span className="muted">
            {attachment.availability === "EXPIRED"
              ? "文件已过期"
              : formatFileSize(attachment.sizeBytes)}
          </span>
          <button
            type="button"
            className="qa-chip-remove"
            aria-label={`移除附件 ${attachment.filename}`}
            disabled={disabled}
            onClick={() => onRemove(attachment.attachmentId)}
          >
            移除
          </button>
        </li>
      ))}
    </ul>
  );
}

function PendingUploads({
  pending,
  onRetry,
  onRemove,
}: {
  pending: PendingUpload[];
  onRetry: (entry: PendingUpload) => void;
  onRemove: (key: string) => void;
}) {
  if (pending.length === 0) return null;
  return (
    <ul className="qa-upload-list" aria-label="附件上传状态">
      {pending.map((entry) => (
        <li key={entry.key}>
          <span>{entry.file.name}</span>
          {entry.status === "uploading" ? (
            <span className="muted" role="status">
              正在上传…
            </span>
          ) : (
            <>
              <span className="qa-upload-error" role="alert">
                {entry.error ?? "上传失败。"}
              </span>
              <button type="button" className="link-button" onClick={() => onRetry(entry)}>
                重试
              </button>
              <button type="button" className="link-button" onClick={() => onRemove(entry.key)}>
                移除
              </button>
            </>
          )}
        </li>
      ))}
    </ul>
  );
}

/**
 * Fallback attachment picker consuming QA-10/11. The shared baseline can replace it through
 * QaComponents when the material slice ships its own component.
 */
export function DefaultAttachmentPicker({
  sessionId,
  disabled,
  value,
  onChange,
  onBusyChange,
  ensureSession,
}: AttachmentPickerProps) {
  const inputId = useId();
  const inputRef = useRef<HTMLInputElement>(null);
  const uploads = useAttachmentUploads({
    sessionId,
    value,
    onChange,
    onBusyChange,
    ensureSession,
  });

  function handleFiles(event: ChangeEvent<HTMLInputElement>) {
    const files = event.target.files ? [...event.target.files] : [];
    event.target.value = "";
    if (files.length > 0) void uploads.startFiles(files);
  }

  return (
    <div className="qa-attachment-picker">
      <input
        ref={inputRef}
        id={inputId}
        type="file"
        className="qa-file-input"
        multiple
        disabled={disabled || uploads.busy}
        onChange={handleFiles}
      />
      <label
        htmlFor={inputId}
        title={uploads.busy ? "正在上传…" : "添加附件"}
        className={`qa-icon-button qa-attach-button${disabled || uploads.busy ? " is-disabled" : ""}`}
      >
        <PaperclipIcon />
        <span className="qa-sr-only">{uploads.busy ? "正在上传…" : "添加附件"}</span>
      </label>
      <SelectedAttachments value={value} disabled={disabled} onRemove={uploads.removeAttachment} />
      <PendingUploads
        pending={uploads.pending}
        onRetry={uploads.retry}
        onRemove={uploads.removePending}
      />
      {uploads.sessionError ? (
        <p className="qa-upload-error" role="alert">
          {uploads.sessionError}
        </p>
      ) : null}
    </div>
  );
}
