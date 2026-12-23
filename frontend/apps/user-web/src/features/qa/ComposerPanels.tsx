import { CloseIcon } from "./icons";
import type { ComposerError } from "./composer-actions";
import { ContextLimitAlert } from "./ContextLimitAlert";

export function ComposerErrorBanner({
  error,
  disabled,
  focusDraft,
  onEditRejectedAnswer,
}: {
  error: ComposerError | null;
  disabled: boolean;
  focusDraft: () => void;
  onEditRejectedAnswer?: () => void;
}) {
  if (!error) return null;
  if (typeof error !== "string") {
    return (
      <ContextLimitAlert
        disabled={disabled}
        onEdit={error.answerId ? onEditRejectedAnswer : focusDraft}
      />
    );
  }
  return (
    <p className="qa-composer-error notice notice-error" role="alert">
      {error}
    </p>
  );
}

export function ComposerEditingBanner({ onCancelEdit }: { onCancelEdit: () => void }) {
  return (
    <div className="qa-editing-banner" role="status">
      <span>正在编辑问题，发送后将生成新版本。</span>
      <button type="button" className="qa-text-button qa-editing-cancel" onClick={onCancelEdit}>
        <CloseIcon />
        <span>取消编辑</span>
      </button>
    </div>
  );
}
