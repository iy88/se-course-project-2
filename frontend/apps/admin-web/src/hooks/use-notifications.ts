import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import {
  applyNotificationRead,
  notificationCacheRoot,
  notificationListKey,
  notificationSessionKey,
  notificationUnreadCountKey,
  type NotificationListQuery,
  type SiteNotificationPage,
} from "@project2/api-client/notifications";
import { api } from "../api";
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
