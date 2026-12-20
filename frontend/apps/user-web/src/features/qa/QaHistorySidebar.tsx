import { useMemo, type ReactNode } from "react";
import type { Identity } from "../../identity";
import { qaErrorMessage } from "./api";
import { HistoryItem } from "./HistoryItem";
import { flattenHistory, groupSessions } from "./history-utils";
import { useQaHistory } from "./hooks";
import { CloseIcon, PlusIcon, RefreshIcon } from "./icons";
import { QaIconButton } from "./message-components";
import { useQaHistoryDelete } from "./useQaHistoryDelete";

export type QaHistorySidebarProps = {
  identity: Identity | null;
  currentSessionId: string | null;
  mobileOpen: boolean;
  onCloseMobile: () => void;
  onNavigate?: () => void;
  onAfterDeleteCurrent?: () => void;
  footer?: ReactNode;
};

function SidebarHeader({
  onCloseMobile,
  refreshing,
  onRefresh,
  onNavigate,
}: {
  onCloseMobile: () => void;
  refreshing: boolean;
  onRefresh: () => void;
  onNavigate?: () => void;
}) {
  return (
    <>
      <div className="qa-sidebar-head">
        <h2>问答记录</h2>
        <QaIconButton
          className="qa-drawer-close"
          label="关闭历史"
          title="关闭历史"
          onClick={onCloseMobile}
        >
          <CloseIcon />
        </QaIconButton>
      </div>
      <div className="qa-sidebar-actions">
        <a href="/qa" className="qa-sidebar-new" onClick={onNavigate}>
          <PlusIcon />
          <span>新建问答</span>
        </a>
        <QaIconButton
          className="qa-sidebar-refresh"
          label={refreshing ? "正在刷新历史" : "刷新历史"}
          title="刷新历史"
          disabled={refreshing}
          onClick={onRefresh}
        >
          <RefreshIcon />
        </QaIconButton>
      </div>
    </>
  );
}

export function QaHistorySidebar({
  identity,
  currentSessionId,
  mobileOpen,
  onCloseMobile,
  onNavigate,
  onAfterDeleteCurrent,
  footer,
}: QaHistorySidebarProps) {
  const history = useQaHistory(identity);
  const deletion = useQaHistoryDelete(identity, currentSessionId, onAfterDeleteCurrent);
  const flattened = useMemo(() => flattenHistory(history.data?.pages), [history.data]);
  const groups = useMemo(() => groupSessions(flattened.items), [flattened.items]);

  return (
    <aside className={`qa-sidebar${mobileOpen ? " is-open" : ""}`} aria-label="问答历史">
      <SidebarHeader
        onCloseMobile={onCloseMobile}
        refreshing={history.isFetching}
        onRefresh={() => void history.refetch()}
        onNavigate={onNavigate}
      />
      {deletion.deleteError ? (
        <p className="qa-history-error" role="alert">
          {deletion.deleteError}
        </p>
      ) : null}
      {history.isPending ? (
        <p className="muted qa-history-status" role="status">
          正在加载问答记录…
        </p>
      ) : null}
      {history.isError && !history.data ? (
        <div className="qa-history-error" role="alert">
          <span>{qaErrorMessage(history.error)}</span>
          <button type="button" className="link-button" onClick={() => void history.refetch()}>
            重试
          </button>
        </div>
      ) : null}
      {history.data && flattened.items.length === 0 ? (
        <p className="muted qa-history-status">暂无历史会话。</p>
      ) : null}
      <nav className="qa-history-groups" aria-label="历史会话列表">
        {groups.map((group) => (
          <section key={group.label} className="qa-history-group">
            <h3>{group.label}</h3>
            <ul>
              {group.items.map((item) => (
                <HistoryItem
                  key={item.sessionId}
                  item={item}
                  active={item.sessionId === currentSessionId}
                  confirming={deletion.confirmingId === item.sessionId}
                  deleting={deletion.deletingId === item.sessionId}
                  onNavigate={onNavigate}
                  onRequestDelete={deletion.requestDelete}
                  onCancelDelete={deletion.cancelDelete}
                  onConfirmDelete={deletion.confirmDelete}
                />
              ))}
            </ul>
          </section>
        ))}
      </nav>
      {history.hasNextPage ? (
        <button
          type="button"
          className="qa-history-more"
          disabled={history.isFetchingNextPage}
          onClick={() => void history.fetchNextPage()}
        >
          {history.isFetchingNextPage ? "正在加载…" : "加载更早记录"}
        </button>
      ) : null}
      {footer ? <div className="qa-sidebar-footer">{footer}</div> : null}
    </aside>
  );
}
