import { Link, useRouterState } from "@tanstack/react-router";
import type { ReactNode } from "react";
import { canUse, isProtectedPath } from "../identity";
import { accessLevelLabel, identityErrorMessage } from "../messages";
import { sessionIdentity, type SessionState } from "../session";

type SignOutState = {
  error: string | undefined;
  isPending: boolean;
  start: () => void;
};

type Props = {
  session: SessionState;
  onRetryIdentity: () => void;
  signOut: SignOutState;
};

const mark = (
  <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" aria-hidden="true">
    <path d="M4 5.4A2.4 2.4 0 0 1 6.4 3H20v14.6H6.4A2.4 2.4 0 0 0 4 20V5.4Z" />
    <path d="M20 17.6H6.4" />
    <path d="M8.6 7.6h7.2" />
    <path d="M8.6 10.9h4.6" />
  </svg>
);

function NavItem({
  to,
  children,
}: {
  to: "/" | "/account" | "/teacher" | "/pending";
  children: ReactNode;
}) {
  const pathname = useRouterState({ select: (state) => state.location.pathname });
  const active = to === "/" ? pathname === "/" : pathname === to || pathname.startsWith(`${to}/`);
  return (
    <Link to={to} className={active ? "nav-link nav-link-active" : "nav-link"}>
      {children}
    </Link>
  );
}

export function AppHeader({ session, onRetryIdentity, signOut }: Props) {
  const pathname = useRouterState({ select: (state) => state.location.pathname });
  const identity = sessionIdentity(session);
  const guarded = isProtectedPath(pathname);
  const showSignIn = session.status === "ready" && identity === null && pathname !== "/login";
  // A guarded page shows the same status in the body, so the header stays quiet there.
  const showCheck = session.status === "checking" && !guarded;
  const showUnavailable = session.status === "unavailable" && !guarded;

  return (
    <header className="app-header">
      <div className="app-header-inner">
        <Link to="/" className="brand" aria-label="教学资料平台首页">
          <span className="brand-mark">{mark}</span>
          <span className="brand-text">
            <span className="brand-name">教学资料平台</span>
            <span className="brand-tag">课程资料与学习问答</span>
          </span>
        </Link>
        <nav aria-label="主导航" className="nav">
          <NavItem to="/">首页</NavItem>
          {identity ? (
            <>
              {canUse(identity, "student") ? <NavItem to="/account">我的空间</NavItem> : null}
              {canUse(identity, "teacher") ? <NavItem to="/teacher">教师工作区</NavItem> : null}
              {identity.accessLevel === "PENDING_TEACHER" ? (
                <NavItem to="/pending">审核状态</NavItem>
              ) : null}
            </>
          ) : null}
        </nav>
        <div className="account-bar">
          {showCheck ? (
            <span className="identity-pending" role="status">
              <span className="spinner" aria-hidden="true" />
              正在确认登录状态…
            </span>
          ) : null}
          {identity ? (
            <>
              <span className="account-chip">
                <span className="avatar" aria-hidden="true">
                  {identity.displayName.slice(0, 1)}
                </span>
                <span className="account-name">{identity.displayName}</span>
                <span className="account-level">{accessLevelLabel(identity.accessLevel)}</span>
              </span>
              <button
                type="button"
                className="button button-secondary button-sm"
                onClick={signOut.start}
                disabled={signOut.isPending}
              >
                {signOut.isPending ? "正在退出…" : "退出登录"}
              </button>
            </>
          ) : showSignIn ? (
            <Link to="/login" search={{}} className="header-link">
              登录
            </Link>
          ) : null}
          {showUnavailable ? (
            <span className="notice notice-error" role="alert">
              {identityErrorMessage(session.error)}
              <button type="button" className="link-button" onClick={onRetryIdentity}>
                重试
              </button>
            </span>
          ) : null}
        </div>
      </div>
    </header>
  );
}
