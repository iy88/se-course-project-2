import type { Options } from "./index";
import type { components } from "@project2/contracts";

type Schemas = components["schemas"];

export type SiteNotification = Schemas["SiteNotification"];
export type SiteNotificationPage = Schemas["SiteNotificationPage"];
export type SiteNotificationUnread = Schemas["SiteNotificationUnread"];
export type SiteNotificationRead = Schemas["SiteNotificationRead"];

export type NotificationSubjectType =
  | "COURSE_MAINTENANCE_ITEM"
  | "COURSE_REVIEW_REQUEST"
  | "FEEDBACK";

export type NotificationEventType =
  | "COURSE_REVIEW_SUBMITTED"
  | "COURSE_POOL_AVAILABLE"
  | "COURSE_ADMIN_FALLBACK"
  | "COURSE_TRANSFER_REQUESTED"
  | "COURSE_ASSIGNED"
  | "COURSE_CLAIMED"
  | "COURSE_TRANSFER_RESOLVED"
  | "COURSE_PROGRESS_UPDATED"
  | "COURSE_COMPLETED"
  | "FEEDBACK_ADMIN_FALLBACK"
  | "FEEDBACK_DISPUTED"
  | "FEEDBACK_TRANSFER_REQUESTED"
  | "FEEDBACK_ASSIGNED"
  | "FEEDBACK_REPLIED";

export type NotificationListQuery = { page: number; size: number; unreadOnly: boolean };

export type NotificationSourceFields = Pick<
  SiteNotification,
  "subjectType" | "subjectId" | "eventType" | "transferId"
>;

type NotificationRequest = <T>(path: string, options?: Options) => Promise<T>;

export const DEFAULT_NOTIFICATION_PAGE_SIZE = 20;

const uuidPattern = /^[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}$/iu;

function resourceId(value: string): string {
  if (!uuidPattern.test(value)) {
    throw new TypeError("Expected a UUID resource identifier.");
  }
  return encodeURIComponent(value);
}

export function notificationMethods(request: NotificationRequest) {
  return {
    list: (query: NotificationListQuery, options?: { signal?: AbortSignal }) =>
      request<SiteNotificationPage>("/notifications", {
        query,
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

export function isNotificationRead(notification: Pick<SiteNotification, "readAt">): boolean {
  return notification.readAt !== null;
}

/** Applies the server-provided read time to the cached page. */
export function applyNotificationRead(
  page: SiteNotificationPage,
  notificationId: string,
  readAt: string,
): SiteNotificationPage {
  return {
    ...page,
    items: page.items.map((item) =>
      item.notificationId === notificationId ? { ...item, readAt } : item,
    ),
  };
}

export type NotificationSource =
  | { kind: "maintenance"; itemId: string; transferScoped: false }
  | { kind: "maintenance"; itemId: string; transferScoped: true; transferId: string }
  | { kind: "course-review"; requestId: string }
  | { kind: "feedback"; feedbackId: string }
  | { kind: "unknown" };

/**
 * Resolves the local source route from the notification's opaque business IDs. The server never
 * supplies a URL, and unknown subject types or malformed IDs keep only summary and read state.
 */
export function resolveNotificationSource(
  notification: NotificationSourceFields,
): NotificationSource {
  if (notification.subjectType === "COURSE_MAINTENANCE_ITEM") {
    if (!uuidPattern.test(notification.subjectId)) return { kind: "unknown" };
    if (notification.eventType !== "COURSE_TRANSFER_REQUESTED") {
      return { kind: "maintenance", itemId: notification.subjectId, transferScoped: false };
    }
    if (typeof notification.transferId !== "string" || !uuidPattern.test(notification.transferId)) {
      return { kind: "unknown" };
    }
    return {
      kind: "maintenance",
      itemId: notification.subjectId,
      transferScoped: true,
      transferId: notification.transferId,
    };
  }
  if (notification.subjectType === "COURSE_REVIEW_REQUEST") {
    if (
      notification.eventType !== "COURSE_REVIEW_SUBMITTED" ||
      !uuidPattern.test(notification.subjectId)
    ) {
      return { kind: "unknown" };
    }
    return { kind: "course-review", requestId: notification.subjectId };
  }
  if (notification.subjectType === "FEEDBACK") {
    if (!uuidPattern.test(notification.subjectId)) return { kind: "unknown" };
    return { kind: "feedback", feedbackId: notification.subjectId };
  }
  return { kind: "unknown" };
}

export function notificationSubjectLabel(subjectType: string): string {
  if (subjectType === "COURSE_MAINTENANCE_ITEM") return "课程维护事项";
  if (subjectType === "COURSE_REVIEW_REQUEST") return "课程审核申请";
  if (subjectType === "FEEDBACK") return "反馈处理";
  return "其他来源";
}

export function notificationSourceActionLabel(source: NotificationSource): string | undefined {
  if (source.kind === "maintenance") return "查看课程维护事项";
  if (source.kind === "course-review") return "查看课程审核详情";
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
