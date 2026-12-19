import { Link } from "@tanstack/react-router";
import { QaComposer } from "./QaComposer";
import type { QaComposerProps } from "./QaComposer";

export function QaComposerSlot({
  archived,
  composerProps,
}: {
  archived: boolean;
  composerProps: QaComposerProps;
}) {
  if (archived) {
    return (
      <div className="qa-composer-readonly">
        <p className="muted">会话已归档，不能继续提问、编辑或切换版本。</p>
        <Link to="/qa" search={{}} className="button button-sm">
          新建问答
        </Link>
      </div>
    );
  }
  return <QaComposer {...composerProps} />;
}
