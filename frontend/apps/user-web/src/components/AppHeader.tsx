import { Link } from "@tanstack/react-router";
import { AccountMenu } from "@project2/account-ui";
import { ProductHeader } from "@project2/ui/shell";
import { api } from "../api";
import { canUse } from "../identity";
import { accessLevelLabel } from "../messages";
import { sessionIdentity, type SessionState } from "../session";
import { CourseNavigation } from "./CourseNavigation";
import { MobileNavigation } from "./MobileNavigation";
import { NotificationEntry } from "./NotificationEntry";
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
  const teacher = identity !== null && canUse(identity, "teacher");

  return (
    <ProductHeader
      brand={<Brand signedIn={identity !== null} />}
      mobileNavigation={<MobileNavigation teacher={teacher} signedIn={identity !== null} />}
      navigation={<CourseNavigation teacher={teacher} signedIn={identity !== null} />}
      actions={
        identity ? (
          <>
            <NotificationEntry identity={identity} />
            <AccountMenu
              identity={identity}
              accountApi={api.account}
              accountTag={accessLevelLabel(identity.accessLevel)}
              accountSettings={(close) => (
                <Link
                  to="/account"
                  className="account-link"
                  activeOptions={{ exact: true }}
                  onClick={close}
                >
                  账号设置
                </Link>
              )}
              signingOut={signOut.isPending}
              onSignOut={signOut.start}
            />
          </>
        ) : session.status === "ready" ? (
          <Link to="/login" search={{}} className="header-link">
            登录
          </Link>
        ) : null
      }
    />
  );
}
