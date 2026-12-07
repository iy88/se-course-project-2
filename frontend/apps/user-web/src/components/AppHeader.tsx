import { Link } from "@tanstack/react-router";
import { canUse, type Identity } from "../identity";
import { identityErrorMessage } from "../messages";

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

export function AppHeader({
  identity,
  identityPending,
  identityError,
  onRetryIdentity,
  signOut,
}: Props) {
  return (
    <header className="app-header">
      <Link to="/" className="brand">
        教学资料平台
      </Link>
      <nav aria-label="主导航" className="nav">
        <Link to="/" activeOptions={{ exact: true }}>
          首页
        </Link>
        {identity === null ? (
          <Link to="/login" search={{}}>
            登录
          </Link>
        ) : (
          <>
            {canUse(identity, "student") ? <Link to="/account">我的空间</Link> : null}
            {canUse(identity, "teacher") ? <Link to="/teacher">教师工作区</Link> : null}
            {identity.accessLevel === "PENDING_TEACHER" ? (
              <Link to="/pending">待批状态</Link>
            ) : null}
          </>
        )}
      </nav>
      <div className="account-bar">
        {identityPending ? <span className="muted">正在确认登录状态…</span> : null}
        {identity ? (
          <>
            <span className="account-name">{identity.displayName}</span>
            <button type="button" onClick={signOut.start} disabled={signOut.isPending}>
              {signOut.isPending ? "正在退出…" : "退出登录"}
            </button>
          </>
        ) : null}
        {identityError ? (
          <span className="notice notice-error" role="alert">
            {identityErrorMessage(identityError)}
            <button type="button" onClick={onRetryIdentity} className="link-button">
              重试
            </button>
          </span>
        ) : null}
      </div>
    </header>
  );
}
