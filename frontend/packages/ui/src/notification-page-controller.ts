import { useState, type Dispatch, type SetStateAction } from "react";
import type {
  NotificationInboxItem,
  NotificationInboxProps,
  NotificationListState,
  NotificationPageQuery,
} from "./notification-types";

export type NotificationPageState = {
  query: NotificationPageQuery;
  setQuery: Dispatch<SetStateAction<NotificationPageQuery>>;
  changePage: (page: number) => void;
  changeUnreadOnly: (unreadOnly: boolean) => void;
};

export function useNotificationPageState(pageSize: number): NotificationPageState {
  const [query, setQuery] = useState<NotificationPageQuery>({
    page: 1,
    size: pageSize,
    unreadOnly: false,
  });

  function changePage(page: number) {
    setQuery((current) => ({ ...current, page }));
  }

  function changeUnreadOnly(unreadOnly: boolean) {
    setQuery((current) => ({ ...current, page: 1, unreadOnly }));
  }

  return {
    query,
    setQuery,
    changePage,
    changeUnreadOnly,
  };
}

function refreshNotificationPage({
  query,
  setQuery,
  list,
  unread,
}: {
  query: NotificationPageQuery;
  setQuery: Dispatch<SetStateAction<NotificationPageQuery>>;
  list: NotificationListState;
  unread: { refetch: () => unknown };
}) {
  void unread.refetch();
  if (query.page !== 1) {
    setQuery((current) => ({ ...current, page: 1 }));
  } else {
    void list.refetch();
  }
}

export type NotificationPageActionsOptions = {
  pageState: NotificationPageState;
  list: NotificationListState;
  unread: { refetch: () => unknown };
  mark: { mutateAsync: (notificationId: string) => Promise<unknown> };
  sourceMark: {
    start: (id: string) => Promise<unknown>;
    error?: string;
    retry: () => void;
  };
  navigateHref: (href: string) => void;
  hrefOf: (notification: NotificationInboxItem) => string | undefined;
  isRead: (notification: NotificationInboxItem) => boolean;
  listErrorMessage: (error: unknown) => string;
  subjectLabelOf: (subjectType: string) => string;
  sourceLabelOf: (notification: NotificationInboxItem) => string | undefined;
};

export function useNotificationPageActions(
  options: NotificationPageActionsOptions,
): NotificationInboxProps {
  const { pageState, list, unread, mark } = options;
  const { query, setQuery } = pageState;

  function adjustPage(markedCount: number) {
    if (query.unreadOnly && list.data && markedCount > 0) {
      const lastPage = Math.max(1, Math.ceil((list.data.total - markedCount) / query.size));
      if (query.page > lastPage) {
        setQuery((current) => (current === query ? { ...current, page: lastPage } : current));
      }
    }
  }

  async function markBatch(notifications: readonly NotificationInboxItem[]) {
    const results = await Promise.allSettled(
      notifications.map((item) => mark.mutateAsync(item.notificationId)),
    );
    const failed = notifications
      .filter((_, index) => results[index]?.status === "rejected")
      .map((item) => item.notificationId);
    adjustPage(notifications.length - failed.length);
    return failed;
  }

  return {
    items: list.data?.items ?? [],
    total: list.data?.total ?? 0,
    page: list.data?.page ?? query.page,
    size: list.data?.size ?? query.size,
    unreadOnly: query.unreadOnly,
    onUnreadOnlyChange: pageState.changeUnreadOnly,
    onRefresh: () => refreshNotificationPage({ query, setQuery, list, unread }),
    refreshing: list.isFetching && !list.isPending,
    onPageChange: pageState.changePage,
    loading: list.isPending,
    errorMessage: list.isError ? options.listErrorMessage(list.error) : undefined,
    onRetry: () => void list.refetch(),
    sourceTypeLabelOf: options.subjectLabelOf,
    sourceLabelOf: options.sourceLabelOf,
    onOpenSource: (notification) => {
      const href = options.hrefOf(notification);
      if (!href) {
        if (!options.isRead(notification)) {
          void options.sourceMark.start(notification.notificationId).then(
            () => adjustPage(1),
            () => undefined,
          );
        }
        return;
      }
      if (options.isRead(notification)) {
        options.navigateHref(href);
        return;
      }
      // Finish the write before a reload of the destination can cancel it.
      const open = () => options.navigateHref(href);
      void options.sourceMark.start(notification.notificationId).then(open, open);
    },
    onBatchRead: markBatch,
    sourceMarkError: options.sourceMark.error,
    onRetrySourceMark: options.sourceMark.retry,
  };
}
