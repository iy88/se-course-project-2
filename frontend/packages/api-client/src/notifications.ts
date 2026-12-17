import type { Options } from "./index";
import type { components } from "@project2/contracts";

type Schemas = components["schemas"];

export type SiteNotification = Schemas["SiteNotification"];
export type SiteNotificationPage = Schemas["SiteNotificationPage"];
export type SiteNotificationUnread = Schemas["SiteNotificationUnread"];
export type SiteNotificationRead = Schemas["SiteNotificationRead"];

export type NotificationListQuery = { page: number; size: number; unreadOnly: boolean };
export type NotificationListRequest = {
  page?: number;
  size?: number;
  unreadOnly?: boolean;
};

type NotificationRequest = <T>(path: string, options?: Options) => Promise<T>;

export const DEFAULT_NOTIFICATION_PAGE_SIZE = 20;

const uuidPattern = /^[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}$/iu;

export function isNotificationUuid(value: string): boolean {
  return uuidPattern.test(value);
}

function resourceId(value: string): string {
  if (!uuidPattern.test(value)) {
    throw new TypeError("Expected a UUID resource identifier.");
  }
  return encodeURIComponent(value);
}

export function notificationMethods(request: NotificationRequest) {
  return {
    list: (query: NotificationListRequest = {}, options?: { signal?: AbortSignal }) =>
      request<SiteNotificationPage>("/notifications", {
        query: {
          page: query.page,
          size: query.size,
          ...(query.unreadOnly === undefined ? {} : { unreadOnly: query.unreadOnly }),
        },
        signal: options?.signal,
      }),
    unreadCount: (options?: { signal?: AbortSignal }) =>
      request<SiteNotificationUnread>("/notifications/unread-count", {
        signal: options?.signal,
      }),
    markRead: (notificationId: string) =>
      request<SiteNotificationRead>(`/notifications/${resourceId(notificationId)}/read`, {
        method: "POST",
      }),
  };
}

/** Cache root cleared with the signed-in session; keys also carry account and session issue time. */
export const notificationCacheRoot = ["notifications"] as const;

export function notificationListKey(
  accountId: string,
  sessionIssuedAt: string,
  query: NotificationListQuery,
) {
  return [
    ...notificationCacheRoot,
    accountId,
    sessionIssuedAt,
    "list",
    query.page,
    query.size,
    query.unreadOnly,
  ] as const;
}

export function notificationUnreadCountKey(accountId: string, sessionIssuedAt: string) {
  return [...notificationCacheRoot, accountId, sessionIssuedAt, "unread-count"] as const;
}

export function notificationSessionKey(accountId: string, sessionIssuedAt: string) {
  return [...notificationCacheRoot, accountId, sessionIssuedAt] as const;
}

export function isNotificationRead(notification: SiteNotification): boolean {
  return notification.readAt !== null || notification.read;
}

/** Keeps the first server-provided read time when a repeated mark response is applied. */
export function applyNotificationRead(
  page: SiteNotificationPage,
  notificationId: string,
  readAt: string,
): SiteNotificationPage {
  return {
    ...page,
    items: page.items.map((item) =>
      item.notificationId === notificationId
        ? { ...item, read: true, readAt: item.readAt ?? readAt }
        : item,
    ),
  };
}

export type NotificationSource =
  | {
      kind: "maintenance";
      itemId: string;
      transferScoped: boolean;
      transferId?: string;
    }
  | { kind: "feedback"; feedbackId: string }
  | { kind: "unknown" };

type SourceFields = Pick<
  SiteNotification,
  "subjectType" | "subjectId" | "eventType" | "transferId"
>;

/**
 * Resolves the local source route from the notification's opaque business IDs. The server never
 * supplies a URL, and unknown subject types or malformed IDs keep only summary and read state.
 */
export function resolveNotificationSource(notification: SourceFields): NotificationSource {
  if (notification.subjectType === "COURSE_MAINTENANCE_ITEM") {
    if (!uuidPattern.test(notification.subjectId)) return { kind: "unknown" };
    const transferScoped = notification.eventType === "COURSE_TRANSFER_REQUESTED";
    if (!transferScoped) {
      return { kind: "maintenance", itemId: notification.subjectId, transferScoped: false };
    }
    const transferId =
      typeof notification.transferId === "string" && uuidPattern.test(notification.transferId)
        ? notification.transferId
        : "";
    return {
      kind: "maintenance",
      itemId: notification.subjectId,
      transferScoped: true,
      transferId,
    };
  }
  if (notification.subjectType === "FEEDBACK") {
    if (!uuidPattern.test(notification.subjectId)) return { kind: "unknown" };
    return { kind: "feedback", feedbackId: notification.subjectId };
  }
  return { kind: "unknown" };
}

export function notificationSubjectLabel(subjectType: string): string {
  if (subjectType === "COURSE_MAINTENANCE_ITEM") return "课程维护事项";
  if (subjectType === "FEEDBACK") return "反馈处理";
  return "其他来源";
}

export function notificationSourceActionLabel(source: NotificationSource): string | undefined {
  if (source.kind === "maintenance") return "查看课程维护事项";
  if (source.kind === "feedback") return "查看反馈详情";
  return undefined;
}

function errorFacts(error: unknown): { status?: number; code?: string } {
  if (typeof error !== "object" || error === null) return {};
  const record = error as { status?: unknown; code?: unknown };
  return {
    status: typeof record.status === "number" ? record.status : undefined,
    code: typeof record.code === "string" ? record.code : undefined,
  };
}

export function notificationErrorMessage(
  error: unknown,
  fallback = "通知加载失败，请重试。",
): string {
  const { status } = errorFacts(error);
  switch (status) {
    case 400:
      return "通知查询参数无效，请刷新后重试。";
    case 401:
      return "登录状态已失效，请重新登录。";
    case 403:
      return "当前账号无权查看通知。";
    case 503:
      return "通知服务暂不可用，请稍后重试。";
    default:
      return fallback;
  }
}

export function notificationMarkErrorMessage(error: unknown): string {
  const { status } = errorFacts(error);
  if (status === 404) return "该通知不存在或已不可查看。";
  if (status === 503) return "标为已读服务暂不可用，请稍后重试。";
  return "标为已读失败，请重试。";
}
