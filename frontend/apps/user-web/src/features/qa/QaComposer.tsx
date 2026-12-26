import { useId, type FormEvent, type KeyboardEvent } from "react";
import type {
  AttachmentPickerProps,
  QaGenerationCapabilities,
  QaGenerationOptionsDraft,
} from "@project2/api-client";
import { useQaScope } from "./QaSource";
import { ComposerInput } from "./ComposerInput";
import type { ComposerError } from "./composer-actions";
import { ComposerEditingBanner, ComposerErrorBanner } from "./ComposerPanels";
import { QaGenerationOptionsControl } from "./QaGenerationOptionsControl";
import { ComposerToolbar } from "./ComposerToolbar";
import type { QaComponents } from "./component-types";
import type { QaAttachmentView, QaContextUsage, QaSseStatus } from "./types";
import { useComposerEditor } from "./useComposerEditor";
import { useComposerOptions } from "./useComposerOptions";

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
  attachmentLimits?: AttachmentPickerProps["attachmentLimits"];
  attachmentBusy: boolean;
  onAttachmentBusyChange: (busy: boolean) => void;
  ensureSession?: () => Promise<string>;
  onSubmit: (text: string) => void;
  contextUsage: QaContextUsage | null;
  streamStatus: QaSseStatus;
  error: ComposerError | null;
  onEditRejectedAnswer?: () => void;
  components: QaComponents;
  options?: QaGenerationOptionsDraft;
  onOptionsChange?: (options: QaGenerationOptionsDraft) => void;
  capabilities?: QaGenerationCapabilities | null;
};

function canSubmitComposer(
  blocked: boolean,
  editing: boolean,
  draft: string,
  attachments: QaAttachmentView[],
): boolean {
  if (blocked) return false;
  if (editing) return draft.trim() !== "";
  return draft.trim() !== "" || attachments.some((item) => item.availability === "AVAILABLE");
}

function RetrievalScope({ scope, scopeId }: { scope: string; scopeId: string }) {
  return (
    <p
      id={scopeId}
      className="qa-retrieval-scope"
      title={
        scope === "全部可用课程资料" ? undefined : "追问沿用此范围。如需跨课程检索，请新建问答。"
      }
    >
      <svg viewBox="0 0 24 24" aria-hidden="true">
        <circle cx="10.5" cy="10.5" r="7" />
        <path d="m16 16 5 5" />
      </svg>
      本会话检索范围：{scope}
    </p>
  );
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
  attachmentLimits,
  attachmentBusy,
  onAttachmentBusyChange,
  ensureSession,
  onSubmit,
  contextUsage,
  streamStatus,
  error,
  onEditRejectedAnswer,
  components,
  options,
  onOptionsChange,
  capabilities,
}: QaComposerProps) {
  const scope = useQaScope();
  const scopeId = useId();
  const editor = useComposerEditor(draft, editing);
  const { effectiveOptions, updateOptions } = useComposerOptions(
    options,
    onOptionsChange,
    capabilities,
  );
  const actionDisabled = disabled || sending || generating;
  const blocked = actionDisabled || attachmentBusy;
  const canSubmit = canSubmitComposer(blocked, editing, draft, attachments);

  function handleSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (canSubmit) onSubmit(draft);
  }

  function handleKeyDown(event: KeyboardEvent<HTMLTextAreaElement>) {
    if (event.key === "Enter" && !event.shiftKey && !event.nativeEvent.isComposing) {
      event.preventDefault();
      if (canSubmit) onSubmit(draft);
    }
  }

  const pickerProps: AttachmentPickerProps = {
    sessionId,
    disabled: actionDisabled,
    value: attachments,
    attachmentLimits,
    onChange: onAttachmentsChange,
    onBusyChange: onAttachmentBusyChange,
    ensureSession,
  };

  return (
    <form className="qa-composer" onSubmit={handleSubmit} aria-label="提问输入区">
      <ComposerErrorBanner
        error={error}
        disabled={blocked}
        focusDraft={editor.focusDraft}
        onEditRejectedAnswer={onEditRejectedAnswer}
      />
      {scope ? <RetrievalScope scope={scope} scopeId={scopeId} /> : null}
      <div className={`qa-composer-box${editing ? " is-editing" : ""}`}>
        {editing ? <ComposerEditingBanner onCancelEdit={onCancelEdit} /> : null}
        <components.AttachmentPicker {...pickerProps} />
        <ComposerInput
          scopeId={scope ? scopeId : undefined}
          draft={draft}
          preview={editor.preview}
          editing={editing}
          disabled={disabled}
          textareaRef={editor.textareaRef}
          onDraftChange={onDraftChange}
          onKeyDown={handleKeyDown}
        />
        <ComposerToolbar
          generationOptions={
            <QaGenerationOptionsControl
              value={effectiveOptions}
              capabilities={capabilities}
              disabled={actionDisabled}
              onChange={updateOptions}
            />
          }
          preview={editor.preview}
          onTogglePreview={editor.togglePreview}
          streamStatus={streamStatus}
          contextUsage={contextUsage}
          editing={editing}
          sending={sending}
          generating={generating}
          attachmentBusy={attachmentBusy}
          canSubmit={canSubmit}
        />
      </div>
    </form>
  );
}
