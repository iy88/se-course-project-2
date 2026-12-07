import { Link } from "@tanstack/react-router";
import { canUse } from "../identity";
import { sessionIdentity, type SessionState } from "../session";
import { AccountMenu } from "./AccountMenu";
import { CourseNavigation, CourseSearch } from "./CourseNavigation";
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
  const student = identity !== null && canUse(identity, "student");
  const teacher = identity !== null && canUse(identity, "teacher");

  return (
    <header className="app-header">
      <div className="app-header-inner site-width">
        <MobileNavigation teacher={teacher} />
        <Brand signedIn={student} />
        <CourseNavigation teacher={teacher} />
        <div className="header-actions">
          <CourseSearch />
          <div className="account-bar">
            {identity ? (
              <AccountMenu
                identity={identity}
                signingOut={signOut.isPending}
                onSignOut={signOut.start}
              />
            ) : session.status === "ready" ? (
              <Link to="/login" search={{}} className="header-link">
                登录
              </Link>
            ) : null}
          </div>
        </div>
      </div>
    </header>
  );
}
