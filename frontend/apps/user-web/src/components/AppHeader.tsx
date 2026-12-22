import { Link } from "@tanstack/react-router";
import { AccountMenu } from "@project2/account-ui";
import { ProductHeader } from "@project2/ui/shell";
import { NotificationBadge } from "@project2/ui/notification-badge";
import { api } from "../api";
import { useNotificationUnread } from "../hooks/use-notifications";
import { canUse } from "../identity";
import { accessLevelLabel } from "../messages";
import { sessionIdentity, type SessionState } from "../session";
import { CourseNavigation } from "./CourseNavigation";
import { MobileNavigation } from "./MobileNavigation";
import { Brand } from "./SiteFrame";

type Props = {
  session: SessionState;
  signOut: {
    isPending: boolean;
    start: () => void;
  };
};

export function AppHeader({ session, signOut }: Props) {
  const identity = sessionIdentity(session);
  const unread = useNotificationUnread(identity);
  const unreadCount = unread.data?.unreadCount;
  const unreadStatus = unread.isPending ? "loading" : unread.isError ? "error" : "ready";
  const teacher = identity !== null && canUse(identity, "teacher");

  return (
    <ProductHeader
      brand={<Brand signedIn={identity !== null} />}
      mobileNavigation={<MobileNavigation teacher={teacher} signedIn={identity !== null} />}
      navigation={<CourseNavigation teacher={teacher} signedIn={identity !== null} />}
      actions={
        identity ? (
          <AccountMenu
            hasUnreadNotifications={(unreadCount ?? 0) > 0}
            identity={identity}
            accountApi={api.account}
            accountTag={accessLevelLabel(identity.accessLevel)}
            accountLinks={(close) => (
              <>
                <Link to="/notifications" className="account-link" onClick={close}>
                  站内通知 <NotificationBadge status={unreadStatus} count={unreadCount} />
                </Link>
                <Link to="/recent-browsing" className="account-link" onClick={close}>
                  最近浏览
                </Link>
                <Link to="/feedback" className="account-link" onClick={close}>
                  我的反馈
                </Link>
                <Link
                  to="/account"
                  className="account-link"
                  activeOptions={{ exact: true }}
                  onClick={close}
                >
                  账号设置
                </Link>
              </>
            )}
            signingOut={signOut.isPending}
            onSignOut={signOut.start}
          />
        ) : session.status === "ready" ? (
          <Link to="/login" search={{}} className="header-link">
            登录
          </Link>
        ) : null
      }
    />
  );
}
