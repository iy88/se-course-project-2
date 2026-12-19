import { Link } from "@tanstack/react-router";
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
  return (
    <header className="qa-topbar">
      <div className="qa-topbar-left">
        <button
          type="button"
          className="button button-secondary button-sm qa-mobile-history-trigger"
          aria-label="打开历史会话"
          onClick={onOpenMobileHistory}
        >
          历史
        </button>
        <button
          type="button"
          className="button button-secondary button-sm qa-desktop-history-toggle"
          aria-label={historyCollapsed ? "展开历史侧栏" : "收起历史侧栏"}
          onClick={onToggleHistory}
        >
          {historyCollapsed ? "展开历史" : "收起历史"}
        </button>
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
          ) : (
            <p className="qa-origin-line muted">从课程资料中查找答案，回答会附上引用来源。</p>
          )}
        </div>
      </div>
      <Link to="/qa" search={{}} className="button button-secondary button-sm">
        新建问答
      </Link>
    </header>
  );
}
