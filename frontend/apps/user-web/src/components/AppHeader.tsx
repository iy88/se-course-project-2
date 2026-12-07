import { Link, useRouterState } from "@tanstack/react-router";
import type { ReactNode } from "react";
import { canUse, type Identity } from "../identity";
import { accessLevelLabel, identityErrorMessage } from "../messages";

type SignOutState = {
  error: string | undefined;
  isPending: boolean;
  start: () => void;
};

type Props = {
  identity: Identity | null;
  identityPending: boolean;
  identityError: unknown;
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

export function AppHeader({
  identity,
  identityPending,
  identityError,
  onRetryIdentity,
  signOut,
}: Props) {
  const pathname = useRouterState({ select: (state) => state.location.pathname });
  const showSignInAction = identity === null && !identityError && pathname !== "/login";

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
          {identity === null ? null : (
            <>
              {canUse(identity, "student") ? <NavItem to="/account">我的空间</NavItem> : null}
              {canUse(identity, "teacher") ? <NavItem to="/teacher">教师工作区</NavItem> : null}
              {identity.accessLevel === "PENDING_TEACHER" ? (
                <NavItem to="/pending">待批状态</NavItem>
              ) : null}
            </>
          )}
        </nav>
        <div className="account-bar">
          {identityPending ? (
            <span className="identity-pending">
              <span className="spinner" aria-hidden="true" />
              正在确认登录状态…
            </span>
          ) : null}
          {identity ? (
            <span className="account-chip">
              <span className="avatar" aria-hidden="true">
                {identity.displayName.slice(0, 1)}
              </span>
              <span className="account-name">{identity.displayName}</span>
              <span className="account-level">{accessLevelLabel(identity.accessLevel)}</span>
            </span>
          ) : null}
          {identity ? (
            <button
              type="button"
              className="button button-secondary button-sm"
              onClick={signOut.start}
              disabled={signOut.isPending}
            >
              {signOut.isPending ? "正在退出…" : "退出登录"}
            </button>
          ) : showSignInAction ? (
            <Link to="/login" search={{}} className="button button-sm">
              登录
            </Link>
          ) : null}
          {identityError ? (
            <span className="notice notice-error" role="alert">
              {identityErrorMessage(identityError)}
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
