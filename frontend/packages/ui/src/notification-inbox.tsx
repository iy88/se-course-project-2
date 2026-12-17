import { useId, useState } from "react";
import {
  NotificationEmpty,
  NotificationErrorNotice,
  NotificationIcon,
  NotificationList,
  NotificationMarkErrorNotice,
  NotificationPagination,
  NotificationToolbar,
} from "./notification-inbox-parts";
import type { NotificationInboxProps } from "./notification-types";

export type {
  NotificationInboxItem,
  NotificationInboxProps,
  NotificationMarkError,
} from "./notification-types";
export {
  useNotificationPageActions,
  useNotificationPageState,
  type NotificationPageState,
} from "./notification-page-controller";

function useNotificationSelection(
  items: NotificationInboxProps["items"],
  onBatchRead: NotificationInboxProps["onBatchRead"],
) {
  const [selected, setSelected] = useState<ReadonlySet<string> | null>(null);
  const [busy, setBusy] = useState(false);
  const [failedCount, setFailedCount] = useState(0);
  const visibleSelection = items.filter(
    (item) => selected?.has(item.notificationId) && !item.read && item.readAt === null,
  );

  function resetSelection() {
    setSelected(null);
    setFailedCount(0);
  }

  function toggle(id: string) {
    setSelected((current) => {
      if (!current) return null;
      const next = new Set(current);
      if (next.has(id)) next.delete(id);
      else next.add(id);
      return next;
    });
  }

  async function submitSelection() {
    if (busy || visibleSelection.length === 0) return;
    setBusy(true);
    setFailedCount(0);
    try {
      const failed = await onBatchRead(visibleSelection);
      setSelected(failed.length ? new Set(failed) : null);
      setFailedCount(failed.length);
    } finally {
      setBusy(false);
    }
  }

  return {
    selected,
    busy,
    failedCount,
    resetSelection,
    toggle,
    submitSelection,
    count: visibleSelection.length,
    canSelect: items.some((item) => !item.read && item.readAt === null),
    begin: () => setSelected(new Set<string>()),
  };
}

function NotificationBatchActions({
  batch,
  marking,
}: {
  batch: ReturnType<typeof useNotificationSelection>;
  marking: boolean;
}) {
  if (!batch.selected) {
    return (
      <button
        type="button"
        className="button button-secondary button-sm notification-filter"
        disabled={!batch.canSelect || marking}
        onClick={batch.begin}
      >
        <NotificationIcon name="check" />
        批量已读
      </button>
    );
  }
  return (
    <>
      <button
        type="button"
        className="button button-secondary button-sm"
        disabled={batch.busy}
        onClick={batch.resetSelection}
      >
        取消
      </button>
      <button
        type="button"
        className="button button-sm notification-filter"
        disabled={batch.busy || batch.count === 0}
        onClick={() => void batch.submitSelection()}
      >
        <NotificationIcon name="check" />
        {batch.busy ? "正在标读…" : `标为已读（${batch.count}）`}
      </button>
    </>
  );
}

export function NotificationInbox({
  items,
  total,
  page,
  size,
  unreadOnly,
  onUnreadOnlyChange,
  onRefresh,
  refreshing = false,
  onPageChange,
  loading = false,
  errorMessage,
  onRetry,
  sourceTypeLabelOf,
  sourceLabelOf,
  onOpenSource,
  onMarkRead,
  onBatchRead,
  markingId,
  markError,
  sourceMarkError,
  onRetrySourceMark,
}: NotificationInboxProps) {
  const titleId = useId();
  const batch = useNotificationSelection(items, onBatchRead);
  const { selected, busy, failedCount, resetSelection, toggle } = batch;

  function changePage(nextPage: number) {
    if (busy) return;
    resetSelection();
    onPageChange(nextPage);
  }
  return (
    <section className="notification-inbox" aria-labelledby={titleId}>
      <h2 id={titleId} className="visually-hidden">
        通知列表
      </h2>
      <NotificationToolbar
        unreadOnly={unreadOnly}
        onUnreadOnlyChange={(value) => {
          resetSelection();
          onUnreadOnlyChange(value);
        }}
        onRefresh={() => {
          resetSelection();
          onRefresh();
        }}
        busy={busy}
        batchActions={
          unreadOnly && <NotificationBatchActions batch={batch} marking={!!markingId} />
        }
        refreshing={refreshing}
      />
      <NotificationErrorNotice errorMessage={errorMessage} onRetry={onRetry} />
      <NotificationMarkErrorNotice
        items={items}
        markError={markError}
        markingId={markingId}
        onMarkRead={onMarkRead}
      />
      {sourceMarkError ? (
        <div className="notice notice-error notification-mark-error" role="alert">
          <span>{sourceMarkError}</span>
          <button type="button" className="link-button" disabled={busy} onClick={onRetrySourceMark}>
            重试标读
          </button>
        </div>
      ) : null}
      {failedCount > 0 ? (
        <p className="notice notice-error" role="alert">
          {failedCount} 条通知标读失败，请重试。
        </p>
      ) : null}
      {loading ? (
        <p className="notification-status" role="status">
          正在加载通知…
        </p>
      ) : null}
      {!loading && !errorMessage && items.length === 0 ? (
        <NotificationEmpty unreadOnly={unreadOnly} page={page} onPageChange={changePage} />
      ) : null}
      {!errorMessage && items.length > 0 ? (
        <NotificationList
          items={items}
          markingId={markingId}
          selection={selected ? { ids: selected, disabled: busy, toggle } : undefined}
          sourceTypeLabelOf={sourceTypeLabelOf}
          sourceLabelOf={sourceLabelOf}
          onOpenSource={onOpenSource}
          onMarkRead={onMarkRead}
        />
      ) : null}
      {!loading && !errorMessage && (total > 0 || page > 1) ? (
        <NotificationPagination page={page} size={size} total={total} onPageChange={changePage} />
      ) : null}
    </section>
  );
}

export function NotificationCenterPage({ inbox }: { inbox: NotificationInboxProps }) {
  return (
    <section className="page notification-page">
      <header className="page-head">
        <h1>站内通知</h1>
        <p className="lead">查看本人收到的课程维护事项与反馈通知。</p>
      </header>
      <div className="panel">
        <NotificationInbox {...inbox} />
      </div>
    </section>
  );
}
