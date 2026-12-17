import {
  DEFAULT_NOTIFICATION_PAGE_SIZE,
  isNotificationRead,
  notificationErrorMessage,
  notificationMarkErrorMessage,
  notificationSourceActionLabel,
  notificationSubjectLabel,
  resolveNotificationSource,
  type NotificationListQuery,
  type SiteNotification,
} from "@project2/api-client/notifications";
import { NotificationInbox, type NotificationMarkError } from "@project2/ui/notification-inbox";
import { useNavigate } from "@tanstack/react-router";
import { useState } from "react";
import { notificationSourceHref } from "../features/notifications/source";
import {
  useMarkNotificationRead,
  useNotificationIdentity,
  useNotificationList,
  useNotificationUnread,
} from "../hooks/use-notifications";

type MarkOutcome = "ok" | "failed" | "unauthorized";

export function NotificationsPage() {
  const navigate = useNavigate();
  const identity = useNotificationIdentity();
  const [query, setQuery] = useState<NotificationListQuery>({
    page: 1,
    size: DEFAULT_NOTIFICATION_PAGE_SIZE,
    unreadOnly: false,
  });
  const [markingId, setMarkingId] = useState<string | null>(null);
  const [markError, setMarkError] = useState<NotificationMarkError | null>(null);
  const list = useNotificationList(identity, query);
  const unread = useNotificationUnread(identity);
  const mark = useMarkNotificationRead(identity);

  function fallbackPageIfNeeded(notification: SiteNotification) {
    if (
      query.unreadOnly &&
      query.page > 1 &&
      list.data?.items.length === 1 &&
      list.data.items[0]?.notificationId === notification.notificationId
    ) {
      setQuery((current) => ({ ...current, page: Math.max(1, current.page - 1) }));
    }
  }

  async function markNotification(notification: SiteNotification): Promise<MarkOutcome> {
    if (isNotificationRead(notification)) return "ok";
    setMarkingId(notification.notificationId);
    setMarkError(null);
    try {
      await mark.mutateAsync(notification.notificationId);
      fallbackPageIfNeeded(notification);
      return "ok";
    } catch (failure) {
      const status =
        typeof failure === "object" && failure !== null && "status" in failure
          ? failure.status
          : undefined;
      if (status === 401) return "unauthorized";
      setMarkError({
        notificationId: notification.notificationId,
        message: notificationMarkErrorMessage(failure),
      });
      return "failed";
    } finally {
      setMarkingId(null);
    }
  }

  function changeUnreadOnly(unreadOnly: boolean) {
    setMarkError(null);
    setQuery((current) => ({ ...current, page: 1, unreadOnly }));
  }

  function refresh() {
    setMarkError(null);
    void unread.refetch();
    if (query.page !== 1) {
      setQuery((current) => ({ ...current, page: 1 }));
    } else {
      void list.refetch();
    }
  }

  async function openSource(notification: SiteNotification) {
    const href = notificationSourceHref(notification);
    if (!href) return;
    const outcome = await markNotification(notification);
    if (outcome === "unauthorized") return;
    void navigate({ href });
  }

  function sourceTypeLabel(subjectType: string) {
    return notificationSubjectLabel(subjectType);
  }

  function sourceLabel(notification: SiteNotification) {
    return notificationSourceActionLabel(resolveNotificationSource(notification));
  }

  return (
    <section className="page notification-page">
      <header className="page-head">
        <h1>站内通知</h1>
        <p className="lead">查看本人收到的课程维护事项与反馈通知。</p>
      </header>
      <div className="panel">
        <NotificationInbox
          items={list.data?.items ?? []}
          total={list.data?.total ?? 0}
          page={list.data?.page ?? query.page}
          size={list.data?.size ?? query.size}
          unreadOnly={query.unreadOnly}
          onUnreadOnlyChange={changeUnreadOnly}
          onRefresh={refresh}
          refreshing={list.isFetching && !list.isPending}
          onPageChange={(page) => setQuery((current) => ({ ...current, page }))}
          loading={list.isPending}
          errorMessage={list.isError ? notificationErrorMessage(list.error) : undefined}
          onRetry={() => void list.refetch()}
          sourceTypeLabelOf={sourceTypeLabel}
          sourceLabelOf={sourceLabel}
          onOpenSource={(notification) => void openSource(notification)}
          onMarkRead={(notification) => void markNotification(notification)}
          markingId={markingId}
          markError={markError}
        />
      </div>
    </section>
  );
}
