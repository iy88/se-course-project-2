import type { ReactNode } from "react";
import { ContextRing } from "./ContextRing";
import { EyeIcon, SendIcon } from "./icons";
import type { QaContextUsage, QaSseStatus } from "./types";

function sendLabel(
  editing: boolean,
  sending: boolean,
  generating: boolean,
  attachmentBusy: boolean,
) {
  if (sending) return "正在发送…";
  if (generating) return "正在生成…";
  if (attachmentBusy) return "附件上传中…";
  return editing ? "发送修改" : "发送";
}

export function ComposerToolbar({
  attachmentPicker,
  preview,
  onTogglePreview,
  streamStatus,
  contextUsage,
  editing,
  sending,
  generating,
  attachmentBusy,
  canSubmit,
  optionsOpen,
  onToggleOptions,
}: {
  attachmentPicker: ReactNode;
  preview: boolean;
  onTogglePreview: () => void;
  streamStatus: QaSseStatus;
  contextUsage: QaContextUsage | null;
  editing: boolean;
  sending: boolean;
  generating: boolean;
  attachmentBusy: boolean;
  canSubmit: boolean;
  optionsOpen?: boolean;
  onToggleOptions?: () => void;
}) {
  const label = sendLabel(editing, sending, generating, attachmentBusy);
  return (
    <div className="qa-composer-toolbar">
      <div className="qa-composer-attachments">{attachmentPicker}</div>
      {onToggleOptions ? (
        <button
          type="button"
          className={`qa-option-toggle${optionsOpen ? " is-active" : ""}`}
          aria-expanded={optionsOpen}
          onClick={onToggleOptions}
        >
          生成选项
        </button>
      ) : null}
      <button
        type="button"
        className={`qa-icon-button qa-preview-toggle${preview ? " is-active" : ""}`}
        aria-label={preview ? "返回编辑" : "预览"}
        title={preview ? "返回编辑" : "预览"}
        aria-pressed={preview}
        onClick={onTogglePreview}
      >
        <EyeIcon />
      </button>
      <span className="qa-composer-spacer" />
      {streamStatus === "reconnecting" ? (
        <span className="qa-stream-hint" role="status">
          连接中断，正在重连…
        </span>
      ) : null}
      <ContextRing usage={contextUsage} />
      <button
        type="submit"
        className={`qa-send-button${canSubmit ? " is-ready" : ""}`}
        disabled={!canSubmit}
        aria-label={label}
        title={label}
      >
        <SendIcon />
      </button>
    </div>
  );
}
