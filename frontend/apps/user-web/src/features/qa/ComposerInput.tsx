import { useQaSource } from "./QaSource";
import type { KeyboardEvent, RefObject } from "react";
import { QaMarkdown } from "./markdown";

export function ComposerInput({
  scopeId,
  draft,
  preview,
  editing,
  disabled,
  textareaRef,
  onDraftChange,
  onKeyDown,
}: {
  scopeId?: string;
  draft: string;
  preview: boolean;
  editing: boolean;
  disabled: boolean;
  textareaRef: RefObject<HTMLTextAreaElement | null>;
  onDraftChange: (value: string) => void;
  onKeyDown: (event: KeyboardEvent<HTMLTextAreaElement>) => void;
}) {
  const source = useQaSource();
  if (preview) {
    return (
      <div className="qa-composer-preview" aria-label="草稿预览">
        {draft.trim() ? <QaMarkdown markdown={draft} /> : <p className="muted">暂无草稿内容。</p>}
      </div>
    );
  }
  return (
    <textarea
      ref={textareaRef}
      className="qa-composer-textarea"
      rows={1}
      aria-label="输入问题"
      aria-describedby={scopeId}
      title="Enter 发送，Shift + Enter 换行"
      placeholder={editing ? "修改你的问题…" : (source?.example ?? "输入问题…")}
      value={draft}
      disabled={disabled}
      onChange={(event) => onDraftChange(event.target.value)}
      onKeyDown={onKeyDown}
    />
  );
}
