import { PanelLeftIcon } from "./icons";
import { QaIconButton } from "./message-components";
import type { QaSessionSnapshot } from "./types";
import { originDetail, originHref, originTitle } from "./workspace-utils";

export function QaTopbar({
  snapshot,
  historyCollapsed,
  onToggleHistory,
  onOpenMobileHistory,
}: {
  snapshot: QaSessionSnapshot | null;
  historyCollapsed: boolean;
  onToggleHistory: () => void;
  onOpenMobileHistory: () => void;
}) {
  const sourceHref = originHref(snapshot?.origin);
  const toggleLabel = historyCollapsed ? "展开历史侧栏" : "收起历史侧栏";
  return (
    <header className="qa-topbar">
      <div className="qa-topbar-left">
        <QaIconButton
          className="qa-mobile-history-trigger"
          label="打开历史会话"
          title="打开历史会话"
          onClick={onOpenMobileHistory}
        >
          <PanelLeftIcon />
        </QaIconButton>
        <QaIconButton
          className="qa-desktop-history-toggle"
          label={toggleLabel}
          title={toggleLabel}
          onClick={onToggleHistory}
        >
          <PanelLeftIcon />
        </QaIconButton>
        <div className="qa-topbar-title">
          <h1>{snapshot ? originTitle(snapshot.origin) : "问答"}</h1>
          {snapshot ? (
            <p className="qa-origin-line">
              {originDetail(snapshot.origin)}
              {sourceHref ? (
                <a href={sourceHref} className="qa-origin-link">
                  查看来源
                </a>
              ) : null}
            </p>
          ) : null}
        </div>
      </div>
    </header>
  );
}
