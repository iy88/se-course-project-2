export type NotificationBadgeStatus = "loading" | "error" | "ready";

/** Shared unread counter; an unavailable count is never rendered as zero. */
export function NotificationBadge({
  status,
  count,
}: {
  status: NotificationBadgeStatus;
  count?: number;
}) {
  if (status === "loading") return null;
  if (status === "error") {
    return (
      <span className="notification-badge is-error" title="未读数暂不可用">
        <span aria-hidden="true">!</span>
        <span className="visually-hidden">未读数暂不可用</span>
      </span>
    );
  }
  if (count === undefined || !Number.isFinite(count) || count <= 0) return null;
  const normalized = Math.floor(count);
  return (
    <span className="notification-badge">
      <span aria-hidden="true">{normalized > 99 ? "99+" : normalized}</span>
      <span className="visually-hidden">未读 {normalized} 条</span>
    </span>
  );
}
