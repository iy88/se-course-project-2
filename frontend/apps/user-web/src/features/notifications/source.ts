import {
  resolveNotificationSource,
  type NotificationSourceFields,
} from "@project2/api-client/notifications";

export function notificationSourceHref(notification: NotificationSourceFields): string | undefined {
  const source = resolveNotificationSource(notification);
  if (source.kind === "maintenance") {
    const suffix = source.transferScoped
      ? `?transferId=${encodeURIComponent(source.transferId)}`
      : "";
    return `/teacher/maintenance/${encodeURIComponent(source.itemId)}${suffix}`;
  }
  if (source.kind === "feedback") {
    return `/feedback/${encodeURIComponent(source.feedbackId)}`;
  }
  // Course reviews are administrator-only; the user SPA has no target for that source.
  return undefined;
}
