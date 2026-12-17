import { NavigationIcon } from "./shell";
import type { ReactNode } from "react";
import type { NotificationInboxItem, NotificationMarkError } from "./notification-types";

export function NotificationIcon({ name }: { name: "check" | "filter" | "refresh" | "unread" }) {
  const paths = {
    check: "m5 12 4 4L19 6",
    filter: "M3 5h18l-7 8v5l-4 2v-7z",
    refresh: "M20 11a8 8 0 1 0-2 6m2-11v5h-5",
    unread: "M3 6h18v12H3z M3 7l9 6 9-6",
  };
  return (
    <svg
      viewBox="0 0 24 24"
      width="16"
      height="16"
      fill="none"
      stroke="currentColor"
      strokeWidth="1.7"
      strokeLinecap="round"
      strokeLinejoin="round"
      aria-hidden="true"
    >
      <path d={paths[name]} />
    </svg>
  );
}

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

export function NotificationEmpty({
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
          className="button button-secondary button-sm navigation-icon-link"
          aria-label="返回第 1 页"
          title="返回第 1 页"
          onClick={() => onPageChange(1)}
        >
          <NavigationIcon name="back" />
        </button>
      ) : null}
    </div>
  );
}

export function NotificationPagination({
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
  selection,
  onOpenSource,
  onMarkRead,
}: {
  notification: NotificationInboxItem;
  sourceLabel: string | undefined;
  sourceTypeLabel: string;
  marking: boolean;
  selection?: { checked: boolean; disabled: boolean; toggle: () => void };
  onOpenSource: (notification: NotificationInboxItem) => void;
  onMarkRead: (notification: NotificationInboxItem) => void;
}) {
  const read = isRead(notification);
  return (
    <li className="notification-item" data-read={read ? "true" : "false"}>
      {selection ? (
        <input
          type="checkbox"
          className="notification-select"
          aria-label={`选择通知：${notification.summary || notification.reason}`}
          checked={selection.checked}
          disabled={selection.disabled}
          onChange={selection.toggle}
        />
      ) : null}
      <div className="notification-content">
        <div className="notification-meta">
          <span className="notification-source">{sourceTypeLabel}</span>
          <time dateTime={notification.createdAt}>{formatDateTime(notification.createdAt)}</time>
          {read ? (
            <span className="notification-read-state" role="img" aria-label="已读" title="已读">
              <NotificationIcon name="check" />
            </span>
          ) : (
            <button
              type="button"
              className="notification-read-state notification-icon-action"
              aria-label="标为已读"
              aria-description="未读"
              title="未读 · 标为已读"
              disabled={marking || selection !== undefined}
              onClick={() => onMarkRead(notification)}
            >
              <NotificationIcon name="unread" />
            </button>
          )}
        </div>
        <p className="notification-summary">{notification.summary || notification.reason}</p>
        {sourceLabel ? (
          <div className="notification-actions">
            <button
              type="button"
              className="link-button"
              disabled={selection !== undefined}
              onClick={() => onOpenSource(notification)}
            >
              {sourceLabel}
            </button>
          </div>
        ) : null}
      </div>
    </li>
  );
}

export function NotificationToolbar({
  unreadOnly,
  onUnreadOnlyChange,
  onRefresh,
  refreshing,
  batchActions,
  busy,
}: {
  unreadOnly: boolean;
  onUnreadOnlyChange: (unreadOnly: boolean) => void;
  onRefresh: () => void;
  refreshing?: boolean;
  batchActions: ReactNode;
  busy: boolean;
}) {
  return (
    <div className="notification-toolbar">
      <button
        type="button"
        className="button button-secondary button-sm notification-filter"
        aria-pressed={unreadOnly}
        disabled={busy}
        onClick={() => onUnreadOnlyChange(!unreadOnly)}
      >
        <NotificationIcon name="filter" />
        仅看未读
      </button>
      <div className="notification-actions">
        {batchActions}
        <button
          type="button"
          className="button button-secondary button-sm notification-refresh"
          aria-label="刷新"
          title="刷新"
          disabled={refreshing || busy}
          onClick={onRefresh}
        >
          <NotificationIcon name="refresh" />
        </button>
      </div>
    </div>
  );
}

export function NotificationErrorNotice({
  errorMessage,
  onRetry,
}: {
  errorMessage?: string;
  onRetry?: () => void;
}) {
  if (!errorMessage) return null;
  return (
    <div className="notice notice-error" role="alert">
      <span>{errorMessage}</span>
      {onRetry ? (
        <button type="button" className="link-button" onClick={onRetry}>
          重试
        </button>
      ) : null}
    </div>
  );
}

export function NotificationMarkErrorNotice({
  items,
  markError,
  markingId,
  onMarkRead,
}: {
  items: readonly NotificationInboxItem[];
  markError?: NotificationMarkError | null;
  markingId?: string | null;
  onMarkRead: (notification: NotificationInboxItem) => void;
}) {
  if (!markError) return null;
  const failedItem = items.find((item) => item.notificationId === markError.notificationId);
  return (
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
  );
}

export function NotificationList({
  items,
  markingId,
  selection,
  sourceTypeLabelOf,
  sourceLabelOf,
  onOpenSource,
  onMarkRead,
}: {
  items: readonly NotificationInboxItem[];
  markingId?: string | null;
  selection?: {
    ids: ReadonlySet<string>;
    disabled: boolean;
    toggle: (id: string) => void;
  };
  sourceTypeLabelOf: (subjectType: string) => string;
  sourceLabelOf: (notification: NotificationInboxItem) => string | undefined;
  onOpenSource: (notification: NotificationInboxItem) => void;
  onMarkRead: (notification: NotificationInboxItem) => void;
}) {
  return (
    <ol className="notification-list" aria-label="通知列表">
      {items.map((notification) => (
        <NotificationRow
          key={notification.notificationId}
          notification={notification}
          sourceTypeLabel={sourceTypeLabelOf(notification.subjectType)}
          sourceLabel={sourceLabelOf(notification)}
          marking={markingId !== null && markingId !== undefined}
          selection={
            selection && !isRead(notification)
              ? {
                  checked: selection.ids.has(notification.notificationId),
                  disabled: selection.disabled,
                  toggle: () => selection.toggle(notification.notificationId),
                }
              : undefined
          }
          onOpenSource={onOpenSource}
          onMarkRead={onMarkRead}
        />
      ))}
    </ol>
  );
}
