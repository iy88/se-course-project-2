import { useId } from "react";

export type NotificationInboxItem = {
  notificationId: string;
  subjectType: string;
  subjectId: string;
  eventType: string;
  transferId?: string;
  feedbackId?: string;
  summary: string;
  reason: string;
  createdAt: string;
  read: boolean;
  readAt: string | null;
};

export type NotificationMarkError = {
  notificationId: string;
  message: string;
};

const dateTimeFormat = new Intl.DateTimeFormat("zh-CN", {
  dateStyle: "medium",
  timeStyle: "short",
});

function formatDateTime(value: string): string {
  const date = new Date(value);
  return Number.isNaN(date.getTime()) ? value : dateTimeFormat.format(date);
}

function isRead(notification: NotificationInboxItem): boolean {
  return notification.readAt !== null || notification.read;
}

function NotificationEmpty({
  unreadOnly,
  page,
  onPageChange,
}: {
  unreadOnly: boolean;
  page: number;
  onPageChange: (page: number) => void;
}) {
  return (
    <div className="notification-empty">
      <p>{unreadOnly ? "暂无未读通知。" : "暂无通知。"}</p>
      {page > 1 ? (
        <button
          type="button"
          className="button button-secondary button-sm"
          onClick={() => onPageChange(1)}
        >
          返回第 1 页
        </button>
      ) : null}
    </div>
  );
}

function NotificationPagination({
  page,
  size,
  total,
  onPageChange,
}: {
  page: number;
  size: number;
  total: number;
  onPageChange: (page: number) => void;
}) {
  const pageCount = Math.max(1, Math.ceil(total / Math.max(1, size)));
  return (
    <nav className="notification-pagination" aria-label="通知分页">
      <button
        type="button"
        className="button button-secondary button-sm"
        disabled={page <= 1}
        onClick={() => onPageChange(page - 1)}
      >
        上一页
      </button>
      <span className="notification-pagination-status">
        第 {page} / {pageCount} 页，共 {total} 条
      </span>
      <button
        type="button"
        className="button button-secondary button-sm"
        disabled={page >= pageCount}
        onClick={() => onPageChange(page + 1)}
      >
        下一页
      </button>
    </nav>
  );
}

function NotificationRow({
  notification,
  sourceLabel,
  sourceTypeLabel,
  marking,
  onOpenSource,
  onMarkRead,
}: {
  notification: NotificationInboxItem;
  sourceLabel: string | undefined;
  sourceTypeLabel: string;
  marking: boolean;
  onOpenSource: (notification: NotificationInboxItem) => void;
  onMarkRead: (notification: NotificationInboxItem) => void;
}) {
  const read = isRead(notification);
  return (
    <li className="notification-item" data-read={read ? "true" : "false"}>
      <div className="notification-meta">
        <span className="notification-source">{sourceTypeLabel}</span>
        <time dateTime={notification.createdAt}>{formatDateTime(notification.createdAt)}</time>
        <span className={read ? "notification-read-state" : "notification-read-state is-unread"}>
          {read ? "已读" : "未读"}
        </span>
      </div>
      <p className="notification-summary">{notification.summary || notification.reason}</p>
      <div className="notification-actions">
        {sourceLabel ? (
          <button type="button" className="link-button" onClick={() => onOpenSource(notification)}>
            {sourceLabel}
          </button>
        ) : null}
        {!read ? (
          <button
            type="button"
            className="button button-secondary button-sm"
            disabled={marking}
            onClick={() => onMarkRead(notification)}
          >
            {marking ? "正在标读…" : "标为已读"}
          </button>
        ) : null}
      </div>
    </li>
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
  markingId,
  markError,
}: {
  items: readonly NotificationInboxItem[];
  total: number;
  page: number;
  size: number;
  unreadOnly: boolean;
  onUnreadOnlyChange: (unreadOnly: boolean) => void;
  onRefresh: () => void;
  refreshing?: boolean;
  onPageChange: (page: number) => void;
  loading?: boolean;
  errorMessage?: string;
  onRetry?: () => void;
  sourceTypeLabelOf: (subjectType: string) => string;
  sourceLabelOf: (notification: NotificationInboxItem) => string | undefined;
  onOpenSource: (notification: NotificationInboxItem) => void;
  onMarkRead: (notification: NotificationInboxItem) => void;
  markingId?: string | null;
  markError?: NotificationMarkError | null;
}) {
  const titleId = useId();
  const failedItem = markError
    ? items.find((item) => item.notificationId === markError.notificationId)
    : undefined;

  return (
    <section className="notification-inbox" aria-labelledby={titleId}>
      <h2 id={titleId} className="visually-hidden">
        通知列表
      </h2>
      <div className="notification-toolbar">
        <label className="notification-filter">
          <input
            type="checkbox"
            checked={unreadOnly}
            onChange={(event) => onUnreadOnlyChange(event.target.checked)}
          />
          <span>仅看未读</span>
        </label>
        <button
          type="button"
          className="button button-secondary button-sm"
          disabled={refreshing}
          onClick={onRefresh}
        >
          {refreshing ? "正在刷新…" : "刷新"}
        </button>
      </div>

      {errorMessage ? (
        <div className="notice notice-error" role="alert">
          <span>{errorMessage}</span>
          {onRetry ? (
            <button type="button" className="link-button" onClick={onRetry}>
              重试
            </button>
          ) : null}
        </div>
      ) : null}

      {markError ? (
        <div className="notice notice-error notification-mark-error" role="alert">
          <span>{markError.message}</span>
          {failedItem ? (
            <button
              type="button"
              className="link-button"
              disabled={markingId === failedItem.notificationId}
              onClick={() => onMarkRead(failedItem)}
            >
              重试标读
            </button>
          ) : null}
        </div>
      ) : null}

      {loading ? (
        <p className="notification-status" role="status">
          正在加载通知…
        </p>
      ) : null}

      {!loading && !errorMessage && items.length === 0 ? (
        <NotificationEmpty unreadOnly={unreadOnly} page={page} onPageChange={onPageChange} />
      ) : null}

      {!errorMessage && items.length > 0 ? (
        <ol className="notification-list" aria-label="通知列表">
          {items.map((notification) => (
            <NotificationRow
              key={notification.notificationId}
              notification={notification}
              sourceTypeLabel={sourceTypeLabelOf(notification.subjectType)}
              sourceLabel={sourceLabelOf(notification)}
              marking={markingId === notification.notificationId}
              onOpenSource={onOpenSource}
              onMarkRead={onMarkRead}
            />
          ))}
        </ol>
      ) : null}

      {!loading && !errorMessage && (total > 0 || page > 1) ? (
        <NotificationPagination page={page} size={size} total={total} onPageChange={onPageChange} />
      ) : null}
    </section>
  );
}
