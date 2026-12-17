import { useId } from "react";
import {
  NotificationEmpty,
  NotificationErrorNotice,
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
  markingId,
  markError,
}: NotificationInboxProps) {
  const titleId = useId();
  return (
    <section className="notification-inbox" aria-labelledby={titleId}>
      <h2 id={titleId} className="visually-hidden">
        通知列表
      </h2>
      <NotificationToolbar
        unreadOnly={unreadOnly}
        onUnreadOnlyChange={onUnreadOnlyChange}
        onRefresh={onRefresh}
        refreshing={refreshing}
      />
      <NotificationErrorNotice errorMessage={errorMessage} onRetry={onRetry} />
      <NotificationMarkErrorNotice
        items={items}
        markError={markError}
        markingId={markingId}
        onMarkRead={onMarkRead}
      />
      {loading ? (
        <p className="notification-status" role="status">
          正在加载通知…
        </p>
      ) : null}
      {!loading && !errorMessage && items.length === 0 ? (
        <NotificationEmpty unreadOnly={unreadOnly} page={page} onPageChange={onPageChange} />
      ) : null}
      {!errorMessage && items.length > 0 ? (
        <NotificationList
          items={items}
          markingId={markingId}
          sourceTypeLabelOf={sourceTypeLabelOf}
          sourceLabelOf={sourceLabelOf}
          onOpenSource={onOpenSource}
          onMarkRead={onMarkRead}
        />
      ) : null}
      {!loading && !errorMessage && (total > 0 || page > 1) ? (
        <NotificationPagination page={page} size={size} total={total} onPageChange={onPageChange} />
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
