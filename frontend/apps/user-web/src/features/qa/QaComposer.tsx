import { useState, type FormEvent, type KeyboardEvent } from "react";
import {
  defaultGenerationOptionsDraft,
  normalizeOptionsForCapabilities,
  type QaGenerationCapabilities,
  type QaGenerationOptionsDraft,
} from "@project2/api-client";
import { ComposerInput } from "./ComposerInput";
import { ComposerToolbar } from "./ComposerToolbar";
import type { QaComponents } from "./component-types";
import { CloseIcon } from "./icons";
import { QaGenerationOptionsControl } from "./QaGenerationOptionsControl";
import type { QaAttachmentView, QaContextUsage, QaSseStatus } from "./types";
import { useComposerEditor } from "./useComposerEditor";

export type QaComposerProps = {
  sessionId: string | null;
  disabled?: boolean;
  generating: boolean;
  sending: boolean;
  editing: boolean;
  draft: string;
  onDraftChange: (value: string) => void;
  onCancelEdit: () => void;
  attachments: QaAttachmentView[];
  onAttachmentsChange: (value: QaAttachmentView[]) => void;
  attachmentBusy: boolean;
  onAttachmentBusyChange: (busy: boolean) => void;
  ensureSession?: () => Promise<string>;
  onSubmit: (text: string) => void;
  contextUsage: QaContextUsage | null;
  streamStatus: QaSseStatus;
  error: string | null;
  components: QaComponents;
  options?: QaGenerationOptionsDraft;
  onOptionsChange?: (options: QaGenerationOptionsDraft) => void;
  capabilities?: QaGenerationCapabilities | null;
};

function canSubmitComposer(
  disabled: boolean,
  sending: boolean,
  generating: boolean,
  attachmentBusy: boolean,
  editing: boolean,
  draft: string,
  attachments: QaAttachmentView[],
): boolean {
  if (disabled || sending || generating || attachmentBusy) return false;
  if (editing) return draft.trim() !== "";
  return draft.trim() !== "" || attachments.some((item) => item.availability === "AVAILABLE");
}

export function QaComposer({
  sessionId,
  disabled = false,
  generating,
  sending,
  editing,
  draft,
  onDraftChange,
  onCancelEdit,
  attachments,
  onAttachmentsChange,
  attachmentBusy,
  onAttachmentBusyChange,
  ensureSession,
  onSubmit,
  contextUsage,
  streamStatus,
  error,
  components,
  options,
  onOptionsChange,
  capabilities,
}: QaComposerProps) {
  const AttachmentPicker = components.AttachmentPicker;
  const editor = useComposerEditor(draft, editing);
  const [internalOptions, setInternalOptions] = useState<QaGenerationOptionsDraft>(
    defaultGenerationOptionsDraft,
  );
  const [optionsOpen, setOptionsOpen] = useState(false);
  const currentOptions = options ?? internalOptions;
  const effectiveOptions = normalizeOptionsForCapabilities(currentOptions, capabilities);
  const canSubmit = canSubmitComposer(
    disabled,
    sending,
    generating,
    attachmentBusy,
    editing,
    draft,
    attachments,
  );

  function updateOptions(next: QaGenerationOptionsDraft) {
    const normalized = normalizeOptionsForCapabilities(next, capabilities);
    if (options === undefined) setInternalOptions(normalized);
    onOptionsChange?.(normalized);
  }

  function submit() {
    if (canSubmit) onSubmit(draft);
  }

  function handleSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    submit();
  }

  function handleKeyDown(event: KeyboardEvent<HTMLTextAreaElement>) {
    if (event.key === "Enter" && !event.shiftKey && !event.nativeEvent.isComposing) {
      event.preventDefault();
      submit();
    }
  }

  const attachmentPicker = (
    <AttachmentPicker
      sessionId={sessionId}
      disabled={disabled || sending || generating}
      value={attachments}
      onChange={onAttachmentsChange}
      onBusyChange={onAttachmentBusyChange}
      ensureSession={ensureSession}
    />
  );

  return (
    <form className="qa-composer" onSubmit={handleSubmit} aria-label="提问输入区">
      {error ? (
        <p className="qa-composer-error notice notice-error" role="alert">
          {error}
        </p>
      ) : null}
      <div className={`qa-composer-box${editing ? " is-editing" : ""}`}>
        {editing ? (
          <div className="qa-editing-banner" role="status">
            <span>正在编辑问题，发送后将生成新版本。</span>
            <button
              type="button"
              className="qa-text-button qa-editing-cancel"
              onClick={onCancelEdit}
            >
              <CloseIcon />
              <span>取消编辑</span>
            </button>
          </div>
        ) : null}
        <ComposerInput
          draft={draft}
          preview={editor.preview}
          editing={editing}
          disabled={disabled}
          textareaRef={editor.textareaRef}
          onDraftChange={onDraftChange}
          onKeyDown={handleKeyDown}
        />
        {optionsOpen ? (
          <div className="qa-composer-options-panel">
            <QaGenerationOptionsControl
              value={effectiveOptions}
              capabilities={capabilities}
              disabled={disabled || sending || generating}
              onChange={updateOptions}
            />
          </div>
        ) : null}
        <ComposerToolbar
          attachmentPicker={attachmentPicker}
          preview={editor.preview}
          onTogglePreview={editor.togglePreview}
          streamStatus={streamStatus}
          contextUsage={contextUsage}
          editing={editing}
          sending={sending}
          generating={generating}
          attachmentBusy={attachmentBusy}
          canSubmit={canSubmit}
          optionsOpen={optionsOpen}
          onToggleOptions={() => setOptionsOpen((open) => !open)}
        />
      </div>
    </form>
  );
}
