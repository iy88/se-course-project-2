import {
  resolveNotificationSource,
  type SiteNotification,
} from "@project2/api-client/notifications";

export function notificationSourceHref(notification: SiteNotification): string | undefined {
  const source = resolveNotificationSource(notification);
  if (source.kind === "maintenance") {
    const suffix = source.transferScoped
      ? `?transferId=${encodeURIComponent(source.transferId ?? "")}`
      : "";
    return `/teacher/maintenance/${encodeURIComponent(source.itemId)}${suffix}`;
  }
  if (source.kind === "feedback") {
    return `/feedback/${encodeURIComponent(source.feedbackId)}`;
  }
  return undefined;
}
