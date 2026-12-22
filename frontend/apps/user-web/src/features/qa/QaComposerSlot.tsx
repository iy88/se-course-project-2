import { QaComposer, type QaComposerProps } from "./QaComposer";

export function QaComposerSlot({
  archived,
  composerProps,
}: {
  archived: boolean;
  composerProps: QaComposerProps;
}) {
  if (archived) {
    return (
      <div className="qa-composer-area">
        <div className="qa-composer-readonly">
          <p className="muted">会话已归档，不能继续提问、编辑或切换版本。</p>
          <a href="/qa" className="button button-secondary button-sm">
            新建问答
          </a>
        </div>
      </div>
    );
  }
  return (
    <div className="qa-composer-area">
      <QaComposer {...composerProps} />
    </div>
  );
}
