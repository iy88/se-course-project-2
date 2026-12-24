import { useEffect, useId, useLayoutEffect, useRef, useState } from "react";
import type { AttachmentPickerProps } from "@project2/api-client";
import { attachmentAccept, attachmentFormats, supportsAttachment } from "./attachment-upload-flow";
import { CloseIcon, PaperclipIcon } from "./icons";
import { useAttachmentDrop } from "./useAttachmentDrop";
import { AttachmentCard } from "./AttachmentCard";
import { useAttachmentUploads, type PendingUpload } from "./useAttachmentUploads";
import "./qa-attachments.css";

function useAttachmentStrip(count: number) {
  const ref = useRef<HTMLUListElement>(null);
  useLayoutEffect(() => {
    const strip = ref.current;
    if (!strip) return;
    const updateEdges = () => {
      const remaining = strip.scrollWidth - strip.clientWidth - strip.scrollLeft;
      strip.toggleAttribute("data-left", strip.scrollLeft > 1);
      strip.toggleAttribute("data-right", remaining > 1);
    };
    const wheel = (event: WheelEvent) => {
      if (event.ctrlKey || event.shiftKey || event.deltaX || !event.deltaY) return;
      const before = strip.scrollLeft;
      const unit = event.deltaMode === 1 ? 16 : event.deltaMode === 2 ? strip.clientWidth : 1;
      strip.scrollLeft += event.deltaY * unit;
      if (strip.scrollLeft !== before) event.preventDefault();
    };
    const observer = new ResizeObserver(updateEdges);
    observer.observe(strip);
    strip.addEventListener("scroll", updateEdges);
    strip.addEventListener("wheel", wheel, { passive: false });
    updateEdges();
    return () => {
      observer.disconnect();
      strip.removeEventListener("scroll", updateEdges);
      strip.removeEventListener("wheel", wheel);
    };
  }, [count]);
  return ref;
}

function formatLimit(bytes: number) {
  if (bytes % (1024 * 1024) === 0) return `${bytes / (1024 * 1024)} MiB`;
  if (bytes % 1024 === 0) return `${bytes / 1024} KiB`;
  return `${bytes.toLocaleString()} B`;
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
      <div className="qa-upload-info">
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
      </div>
      {entry.status === "error" ? (
        <div className="qa-upload-actions">
          <button
            type="button"
            className="qa-attachment-remove"
            title="移除附件"
            aria-label={`移除附件 ${entry.file.name}`}
            onClick={() => onRemove(entry.key)}
          >
            <CloseIcon />
          </button>
          <button type="button" className="link-button" onClick={() => onRetry(entry)}>
            重试
          </button>
        </div>
      ) : (
        <span className="qa-upload-spinner" aria-hidden="true" />
      )}
    </li>
  );
}

function usePickerUploads({
  sessionId,
  attachmentLimits,
  disabled,
  value,
  onChange,
  onBusyChange,
  ensureSession,
}: AttachmentPickerProps) {
  const [fileError, setFileError] = useState("");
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

  const unavailable = disabled || uploads.busy;
  function addFiles(files: File[]) {
    if (unavailable || !files.length) return;
    const accepted = files.filter(supportsAttachment);
    if (attachmentLimits) {
      const { maxCount, maxBytes } = attachmentLimits;
      if (value.length + uploads.pending.length + accepted.length > maxCount) {
        setFileError(`每次提问最多添加 ${maxCount} 个附件，请减少文件数量后重试。`);
        return;
      }
      if (accepted.some((file) => file.size > maxBytes)) {
        setFileError(`单个附件不能超过 ${formatLimit(maxBytes)}，请重新选择文件。`);
        return;
      }
    }
    setFileError(
      accepted.length === files.length ? "" : `已跳过不支持的文件。支持 ${attachmentFormats}。`,
    );
    if (accepted.length) void uploads.startFiles(accepted);
  }
  return {
    effectiveSessionId,
    uploads,
    unavailable,
    fileError,
    clearError: () => setFileError(""),
    addFiles,
  };
}

/**
 * QA-10/11 upload control. Only confirmed attachments enter `value`; a pending or failed upload
 * never enters the generation request. Session creation is delegated to the workspace owner.
 */
export function AttachmentPicker(props: AttachmentPickerProps) {
  const { attachmentLimits, value } = props;
  const { effectiveSessionId, uploads, unavailable, fileError, clearError, addFiles } =
    usePickerUploads(props);
  const strip = useAttachmentStrip(value.length + uploads.pending.length);
  const hintId = useId();
  const input = useRef<HTMLInputElement>(null);
  useAttachmentDrop(input, addFiles);

  return (
    <div className="qa-attachment-picker">
      <div className="qa-attachment-picker-tools">
        <input
          ref={input}
          type="file"
          hidden
          accept={attachmentAccept}
          multiple
          disabled={unavailable}
          onChange={(event) => {
            const files = Array.from(event.currentTarget.files ?? []);
            event.currentTarget.value = "";
            addFiles(files);
          }}
        />
        <button
          type="button"
          className="qa-icon-button qa-attach-button"
          aria-label="添加附件"
          aria-describedby={hintId}
          disabled={unavailable}
          onClick={() => input.current?.click()}
        >
          <PaperclipIcon />
        </button>
        <span className="qa-tool-hint qa-attachment-hint" id={hintId} role="tooltip">
          上传文档或图片
          {attachmentLimits
            ? `（最多 ${attachmentLimits.maxCount} 个，每个不超过 ${formatLimit(attachmentLimits.maxBytes)}）`
            : null}
          <br />
          {attachmentFormats}
        </span>
      </div>
      {fileError ? (
        <p className="qa-upload-error" role="alert">
          {fileError}{" "}
          <button className="link-button" type="button" onClick={clearError}>
            关闭
          </button>
        </p>
      ) : null}

      {value.length > 0 || uploads.pending.length > 0 ? (
        <ul ref={strip} className="qa-selected-attachments" aria-label="已选附件">
          {value.map((attachment) => (
            <li key={attachment.attachmentId}>
              <AttachmentCard
                sessionId={effectiveSessionId}
                attachment={attachment}
                onRemove={(selected) => uploads.removeAttachment(selected.attachmentId)}
              />
            </li>
          ))}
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
