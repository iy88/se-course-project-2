import { useEffect, useId, useState, type ChangeEvent } from "react";
import type { AttachmentPickerProps } from "@project2/api-client";
import { AttachmentCard } from "./AttachmentCard";
import { useAttachmentUploads, type PendingUpload } from "./useAttachmentUploads";
import "./qa-attachments.css";

const ACCEPTED_FILES = [
  ".pdf",
  ".docx",
  ".pptx",
  ".xlsx",
  ".txt",
  ".md",
  ".csv",
  ".png",
  ".jpg",
  ".jpeg",
  "application/pdf",
  "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
  "application/vnd.openxmlformats-officedocument.presentationml.presentation",
  "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
  "text/plain",
  "text/markdown",
  "text/csv",
  "image/png",
  "image/jpeg",
].join(",");

function PaperclipIcon() {
  return (
    <svg viewBox="0 0 24 24" width="17" height="17" fill="none" aria-hidden="true">
      <path
        d="M20.5 11.5 12 20a5.2 5.2 0 0 1-7.4-7.4l8.7-8.7a3.5 3.5 0 0 1 5 5l-8.7 8.7a1.8 1.8 0 0 1-2.6-2.6l7.9-7.9"
        stroke="currentColor"
        strokeWidth="1.7"
        strokeLinecap="round"
        strokeLinejoin="round"
      />
    </svg>
  );
}

function PendingUploadItem({
  entry,
  onRetry,
  onRemove,
}: {
  entry: PendingUpload;
  onRetry: (entry: PendingUpload) => void;
  onRemove: (key: string) => void;
}) {
  const busy = entry.status !== "error";
  const status =
    entry.status === "hashing"
      ? "正在计算校验值…"
      : entry.status === "uploading"
        ? "正在上传…"
        : entry.status === "confirming"
          ? "正在确认…"
          : entry.error;
  return (
    <li className={`qa-upload-item${entry.status === "error" ? " is-error" : ""}`}>
      <span className="qa-upload-name" title={entry.file.name}>
        {entry.file.name}
      </span>
      <span
        className={entry.status === "error" ? "qa-upload-error" : "muted"}
        role={entry.status === "error" ? "alert" : "status"}
      >
        {status}
      </span>
      {entry.status === "uploading" ? (
        <progress
          className="qa-upload-progress"
          max={100}
          value={entry.progress ?? 0}
          aria-label={`${entry.file.name} 上传进度`}
        />
      ) : null}
      {entry.status === "error" ? (
        <span className="qa-upload-actions">
          <button type="button" className="link-button" onClick={() => onRetry(entry)}>
            重试
          </button>
          <button type="button" className="link-button" onClick={() => onRemove(entry.key)}>
            移除
          </button>
        </span>
      ) : busy ? (
        <span className="qa-upload-spinner" aria-hidden="true" />
      ) : null}
    </li>
  );
}

/**
 * QA-10/11 upload control. Only confirmed attachments enter `value`; a pending or failed upload
 * never enters the generation request. Session creation is delegated to the workspace owner.
 */
export function AttachmentPicker({
  sessionId,
  disabled,
  value,
  onChange,
  onBusyChange,
  ensureSession,
}: AttachmentPickerProps) {
  const inputId = useId();
  const [createdSessionId, setCreatedSessionId] = useState<string | null>(null);
  useEffect(() => {
    if (sessionId) setCreatedSessionId(null);
  }, [sessionId]);
  const effectiveSessionId = sessionId ?? createdSessionId;
  const ensure = ensureSession
    ? async () => {
        const created = await ensureSession();
        setCreatedSessionId(created);
        return created;
      }
    : undefined;
  const uploads = useAttachmentUploads({
    sessionId: effectiveSessionId,
    value,
    onChange,
    onBusyChange,
    ensureSession: ensure,
  });

  function onFiles(event: ChangeEvent<HTMLInputElement>) {
    const files = event.target.files ? [...event.target.files] : [];
    event.target.value = "";
    if (files.length > 0) void uploads.startFiles(files);
  }

  return (
    <div className="qa-attachment-picker">
      <div className="qa-attachment-picker-tools">
        <input
          id={inputId}
          type="file"
          className="qa-file-input"
          accept={ACCEPTED_FILES}
          multiple
          disabled={disabled || uploads.busy}
          onChange={onFiles}
        />
        <label
          htmlFor={inputId}
          className={`qa-attach-button${disabled || uploads.busy ? " is-disabled" : ""}`}
          title={disabled ? "当前不能添加附件" : uploads.busy ? "正在上传…" : "添加附件"}
        >
          <PaperclipIcon />
          <span>{uploads.busy ? "正在上传…" : "添加附件"}</span>
        </label>
        <span className="qa-attachment-hint">
          PDF、Word／PPT／Excel（docx／pptx／xlsx）、文本或图片；确认完成后才可发送。
        </span>
      </div>

      {value.length > 0 ? (
        <div className="qa-selected-attachments" aria-label="已选附件">
          {value.map((attachment) => (
            <AttachmentCard
              key={attachment.attachmentId}
              sessionId={effectiveSessionId}
              attachment={attachment}
              onRemove={(selected) => uploads.removeAttachment(selected.attachmentId)}
            />
          ))}
        </div>
      ) : null}

      {uploads.pending.length > 0 ? (
        <ul className="qa-upload-list" aria-label="附件上传状态">
          {uploads.pending.map((entry) => (
            <PendingUploadItem
              key={entry.key}
              entry={entry}
              onRetry={uploads.retry}
              onRemove={uploads.removePending}
            />
          ))}
        </ul>
      ) : null}

      {uploads.sessionError ? (
        <p className="qa-upload-error" role="alert">
          {uploads.sessionError}
        </p>
      ) : null}
    </div>
  );
}
