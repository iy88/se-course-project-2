import { useState, type Dispatch, type SetStateAction } from "react";
import type {
  NotificationInboxItem,
  NotificationInboxProps,
  NotificationListState,
  NotificationMarkError,
  NotificationPageQuery,
} from "./notification-types";

export type NotificationPageState = {
  query: NotificationPageQuery;
  setQuery: Dispatch<SetStateAction<NotificationPageQuery>>;
  markingId: string | null;
  setMarkingId: Dispatch<SetStateAction<string | null>>;
  markError: NotificationMarkError | null;
  setMarkError: Dispatch<SetStateAction<NotificationMarkError | null>>;
  changePage: (page: number) => void;
  changeUnreadOnly: (unreadOnly: boolean) => void;
};

export function useNotificationPageState(pageSize: number): NotificationPageState {
  const [query, setQuery] = useState<NotificationPageQuery>({
    page: 1,
    size: pageSize,
    unreadOnly: false,
  });
  const [markingId, setMarkingId] = useState<string | null>(null);
  const [markError, setMarkError] = useState<NotificationMarkError | null>(null);

  function changePage(page: number) {
    setQuery((current) => ({ ...current, page }));
  }

  function changeUnreadOnly(unreadOnly: boolean) {
    setMarkError(null);
    setQuery((current) => ({ ...current, page: 1, unreadOnly }));
  }

  return {
    query,
    setQuery,
    markingId,
    setMarkingId,
    markError,
    setMarkError,
    changePage,
    changeUnreadOnly,
  };
}

type MarkNotificationDeps = {
  isRead: (notification: NotificationInboxItem) => boolean;
  mark: { mutateAsync: (notificationId: string) => Promise<unknown> };
  markErrorMessage: (error: unknown) => string;
  setMarkingId: Dispatch<SetStateAction<string | null>>;
  setMarkError: Dispatch<SetStateAction<NotificationMarkError | null>>;
  afterMarked: (notification: NotificationInboxItem) => void;
};

type MarkOutcome = "ok" | "failed" | "unauthorized";

function failureStatus(failure: unknown): unknown {
  return typeof failure === "object" && failure !== null && "status" in failure
    ? failure.status
    : undefined;
}

function fallbackPageIfNeeded(
  notification: NotificationInboxItem,
  query: NotificationPageQuery,
  list: NotificationListState,
  setQuery: Dispatch<SetStateAction<NotificationPageQuery>>,
) {
  if (
    query.unreadOnly &&
    query.page > 1 &&
    list.data?.items.length === 1 &&
    list.data.items[0]?.notificationId === notification.notificationId
  ) {
    setQuery((current) => ({ ...current, page: Math.max(1, current.page - 1) }));
  }
}

async function markNotification(
  notification: NotificationInboxItem,
  deps: MarkNotificationDeps,
): Promise<MarkOutcome> {
  if (deps.isRead(notification)) return "ok";
  deps.setMarkingId(notification.notificationId);
  deps.setMarkError(null);
  try {
    await deps.mark.mutateAsync(notification.notificationId);
    deps.afterMarked(notification);
    return "ok";
  } catch (failure) {
    if (failureStatus(failure) === 401) return "unauthorized";
    deps.setMarkError({
      notificationId: notification.notificationId,
      message: deps.markErrorMessage(failure),
    });
    return "failed";
  } finally {
    deps.setMarkingId(null);
  }
}

function refreshNotificationPage({
  query,
  setQuery,
  list,
  unread,
  setMarkError,
}: {
  query: NotificationPageQuery;
  setQuery: Dispatch<SetStateAction<NotificationPageQuery>>;
  list: NotificationListState;
  unread: { refetch: () => unknown };
  setMarkError: Dispatch<SetStateAction<NotificationMarkError | null>>;
}) {
  setMarkError(null);
  void unread.refetch();
  if (query.page !== 1) {
    setQuery((current) => ({ ...current, page: 1 }));
  } else {
    void list.refetch();
  }
}

async function openNotificationSource({
  notification,
  hrefOf,
  navigateHref,
  markRead,
  skipMarkRead,
}: {
  notification: NotificationInboxItem;
  hrefOf: (notification: NotificationInboxItem) => string | undefined;
  navigateHref: (href: string) => void;
  markRead: (notification: NotificationInboxItem) => Promise<MarkOutcome>;
  skipMarkRead: boolean;
}) {
  const href = hrefOf(notification);
  if (!href) return;
  if (skipMarkRead || (await markRead(notification)) === "ok") {
    navigateHref(href);
  }
}

export type NotificationPageActionsOptions = {
  pageState: NotificationPageState;
  list: NotificationListState;
  unread: { refetch: () => unknown };
  mark: { mutateAsync: (notificationId: string) => Promise<unknown> };
  navigateHref: (href: string) => void;
  hrefOf: (notification: NotificationInboxItem) => string | undefined;
  isRead: (notification: NotificationInboxItem) => boolean;
  listErrorMessage: (error: unknown) => string;
  markErrorMessage: (error: unknown) => string;
  subjectLabelOf: (subjectType: string) => string;
  sourceLabelOf: (notification: NotificationInboxItem) => string | undefined;
};

export function useNotificationPageActions(
  options: NotificationPageActionsOptions,
): NotificationInboxProps {
  const { pageState, list, unread, mark } = options;
  const { query, setQuery, markingId, setMarkingId, markError, setMarkError } = pageState;

  function markRead(notification: NotificationInboxItem) {
    return markNotification(notification, {
      isRead: options.isRead,
      mark,
      markErrorMessage: options.markErrorMessage,
      setMarkingId,
      setMarkError,
      afterMarked: (item) => fallbackPageIfNeeded(item, query, list, setQuery),
    });
  }

  return {
    items: list.data?.items ?? [],
    total: list.data?.total ?? 0,
    page: list.data?.page ?? query.page,
    size: list.data?.size ?? query.size,
    unreadOnly: query.unreadOnly,
    onUnreadOnlyChange: pageState.changeUnreadOnly,
    onRefresh: () => refreshNotificationPage({ query, setQuery, list, unread, setMarkError }),
    refreshing: list.isFetching && !list.isPending,
    onPageChange: pageState.changePage,
    loading: list.isPending,
    errorMessage: list.isError ? options.listErrorMessage(list.error) : undefined,
    onRetry: () => void list.refetch(),
    sourceTypeLabelOf: options.subjectLabelOf,
    sourceLabelOf: options.sourceLabelOf,
    onOpenSource: (notification) =>
      void openNotificationSource({
        notification,
        hrefOf: options.hrefOf,
        navigateHref: options.navigateHref,
        markRead,
        skipMarkRead: markError?.notificationId === notification.notificationId,
      }),
    onMarkRead: (notification) => void markRead(notification),
    markingId,
    markError,
  };
}
