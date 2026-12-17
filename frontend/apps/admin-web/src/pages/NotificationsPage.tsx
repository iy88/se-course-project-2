import { NotificationCenterPage } from "@project2/ui/notification-inbox";
import { useNavigate } from "@tanstack/react-router";
import { useNotificationsPageController } from "../hooks/use-notifications";

export function NotificationsPage() {
  const navigate = useNavigate();
  const inbox = useNotificationsPageController((href) => void navigate({ href }));
  return <NotificationCenterPage inbox={inbox} />;
}
