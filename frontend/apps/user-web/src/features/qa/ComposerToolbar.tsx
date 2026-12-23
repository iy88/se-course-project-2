import type { ReactNode } from "react";
import type { QaThinkingLevel } from "@project2/api-client";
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
  generationOptions,
  preview,
  onTogglePreview,
  streamStatus,
  contextUsage,
  thinkingLevel,
  editing,
  sending,
  generating,
  attachmentBusy,
  canSubmit,
}: {
  generationOptions: ReactNode;
  preview: boolean;
  onTogglePreview: () => void;
  streamStatus: QaSseStatus;
  contextUsage: QaContextUsage | null;
  thinkingLevel: QaThinkingLevel | null;
  editing: boolean;
  sending: boolean;
  generating: boolean;
  attachmentBusy: boolean;
  canSubmit: boolean;
}) {
  const label = sendLabel(editing, sending, generating, attachmentBusy);
  return (
    <div className="qa-composer-toolbar">
      {streamStatus === "reconnecting" ? (
        <span className="qa-stream-hint" role="status">
          连接中断，正在重连…
        </span>
      ) : null}
      <ContextRing usage={contextUsage} thinkingLevel={thinkingLevel} />
      {generationOptions}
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
