import { CloseIcon } from "./icons";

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
