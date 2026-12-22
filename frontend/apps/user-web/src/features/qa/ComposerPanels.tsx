import { type QaGenerationCapabilities, type QaGenerationOptionsDraft } from "@project2/api-client";
import { CloseIcon } from "./icons";
import { QaGenerationOptionsControl } from "./QaGenerationOptionsControl";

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

export function ComposerOptionsPanel({
  open,
  value,
  capabilities,
  disabled,
  onChange,
}: {
  open: boolean;
  value: QaGenerationOptionsDraft;
  capabilities?: QaGenerationCapabilities | null;
  disabled: boolean;
  onChange: (value: QaGenerationOptionsDraft) => void;
}) {
  if (!open) return null;
  return (
    <div className="qa-composer-options-panel">
      <QaGenerationOptionsControl
        value={value}
        capabilities={capabilities}
        disabled={disabled}
        onChange={onChange}
      />
    </div>
  );
}
