import { ContextRing } from "./ContextRing";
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
  preview,
  onTogglePreview,
  streamStatus,
  contextUsage,
  editing,
  sending,
  generating,
  attachmentBusy,
  canSubmit,
}: {
  preview: boolean;
  onTogglePreview: () => void;
  streamStatus: QaSseStatus;
  contextUsage: QaContextUsage | null;
  editing: boolean;
  sending: boolean;
  generating: boolean;
  attachmentBusy: boolean;
  canSubmit: boolean;
}) {
  return (
    <div className="qa-composer-toolbar">
      <button
        type="button"
        className="link-button"
        aria-pressed={preview}
        onClick={onTogglePreview}
      >
        {preview ? "返回编辑" : "预览"}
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
        className="button button-sm qa-send-button"
        disabled={!canSubmit}
        aria-label={editing ? "发送修改" : "发送"}
      >
        {sendLabel(editing, sending, generating, attachmentBusy)}
      </button>
    </div>
  );
}
