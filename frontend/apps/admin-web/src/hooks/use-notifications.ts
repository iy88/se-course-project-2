import { useMutation, useMutationState, useQuery, useQueryClient } from "@tanstack/react-query";
import {
  DEFAULT_NOTIFICATION_PAGE_SIZE,
  applyNotificationRead,
  isNotificationRead,
  notificationCacheRoot,
  notificationErrorMessage,
  notificationListKey,
  notificationMarkErrorMessage,
  notificationSessionKey,
  notificationSourceActionLabel,
  notificationSubjectLabel,
  notificationUnreadCountKey,
  resolveNotificationSource,
  type NotificationListQuery,
  type SiteNotificationPage,
} from "@project2/api-client/notifications";
import {
  useNotificationPageActions,
  useNotificationPageState,
} from "@project2/ui/notification-inbox";
import { api } from "../api";
import { notificationSourceHref } from "../features/notifications/source";
import type { Identity } from "../identity";
import { sessionIdentity, useSessionState } from "../session";

export function useNotificationIdentity(): Identity | null {
  return sessionIdentity(useSessionState());
}

export function useNotificationList(identity: Identity | null, query: NotificationListQuery) {
  return useQuery({
    queryKey: identity
      ? notificationListKey(identity.accountId, identity.session.issuedAt, query)
      : ["notifications", "anonymous", "list", query.page, query.size, query.unreadOnly],
    queryFn: ({ signal }) => api.notifications.list(query, { signal }),
    enabled: identity !== null,
    retry: false,
    staleTime: 0,
    refetchOnMount: "always",
    refetchOnWindowFocus: true,
  });
}

export function useNotificationUnread(identity: Identity | null) {
  return useQuery({
    queryKey: identity
      ? notificationUnreadCountKey(identity.accountId, identity.session.issuedAt)
      : ["notifications", "anonymous", "unread-count"],
    queryFn: ({ signal }) => api.notifications.unreadCount({ signal }),
    enabled: identity !== null,
    retry: false,
    staleTime: 0,
    refetchOnMount: "always",
    refetchOnWindowFocus: true,
  });
}

export function useMarkNotificationRead(identity: Identity | null) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (notificationId: string) => api.notifications.markRead(notificationId),
    onSuccess: (result, notificationId) => {
      if (!identity) return;
      queryClient.setQueriesData<SiteNotificationPage>(
        {
          queryKey: [
            ...notificationCacheRoot,
            identity.accountId,
            identity.session.issuedAt,
            "list",
          ],
        },
        (page) => (page ? applyNotificationRead(page, notificationId, result.readAt) : page),
      );
      void queryClient.invalidateQueries({
        queryKey: notificationSessionKey(identity.accountId, identity.session.issuedAt),
      });
    },
  });
}

function useSourceNotificationRead(
  identity: Identity | null,
  markRead: (id: string) => Promise<unknown>,
) {
  const mutationKey = identity
    ? [...notificationSessionKey(identity.accountId, identity.session.issuedAt), "source-read"]
    : ["notifications", "anonymous", "source-read"];
  const mutation = useMutation({ mutationKey, mutationFn: markRead });
  const latest = useMutationState({
    filters: { mutationKey, exact: true },
    select: (entry) => entry.state,
  }).at(-1);
  const failedId =
    latest?.status === "error" && typeof latest.variables === "string"
      ? latest.variables
      : undefined;
  return {
    start: mutation.mutateAsync,
    error: failedId ? notificationMarkErrorMessage(latest?.error) : undefined,
    retry: () => {
      if (failedId) mutation.mutate(failedId);
    },
  };
}

export function useNotificationsPageController(navigateHref: (href: string) => void) {
  const identity = useNotificationIdentity();
  const pageState = useNotificationPageState(DEFAULT_NOTIFICATION_PAGE_SIZE);
  const list = useNotificationList(identity, pageState.query);
  const unread = useNotificationUnread(identity);
  const mark = useMarkNotificationRead(identity);
  const sourceMark = useSourceNotificationRead(identity, mark.mutateAsync);
  return useNotificationPageActions({
    pageState,
    list,
    unread,
    mark,
    sourceMark,
    navigateHref,
    hrefOf: notificationSourceHref,
    isRead: isNotificationRead,
    listErrorMessage: notificationErrorMessage,
    markErrorMessage: notificationMarkErrorMessage,
    subjectLabelOf: notificationSubjectLabel,
    sourceLabelOf: (notification) =>
      notificationSourceHref(notification) === undefined
        ? undefined
        : notificationSourceActionLabel(resolveNotificationSource(notification)),
  });
}
