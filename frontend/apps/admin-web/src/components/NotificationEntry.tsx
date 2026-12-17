import { Link } from "@tanstack/react-router";
import { NotificationBadge } from "@project2/ui/notification-badge";
import { useNotificationUnread } from "../hooks/use-notifications";
import type { Identity } from "../identity";

export function NotificationEntry({ identity }: { identity: Identity }) {
  const unread = useNotificationUnread(identity);
  const status = unread.isPending ? "loading" : unread.isError ? "error" : "ready";
  return (
    <Link
      to="/notifications"
      className="notification-entry"
      activeProps={{ "aria-current": "page" }}
    >
      <svg
        className="notification-entry-icon"
        viewBox="0 0 24 24"
        fill="none"
        stroke="currentColor"
        strokeWidth="2"
        strokeLinecap="round"
        strokeLinejoin="round"
        aria-hidden="true"
      >
        <path d="M18 8a6 6 0 0 0-12 0c0 7-3 9-3 9h18s-3-2-3-9" />
        <path d="M13.73 21a2 2 0 0 1-3.46 0" />
      </svg>
      <span className="notification-entry-label">站内通知</span>
      <NotificationBadge status={status} count={unread.data?.unreadCount} />
    </Link>
  );
}
