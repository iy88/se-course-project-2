import { Outlet, useRouterState } from "@tanstack/react-router";
import { AppHeader } from "./components/AppHeader";
import { LoginHeader, SiteFooter } from "./components/SiteFrame";
import { IdentityFailure } from "./components/IdentityFailure";
import { LoadingScreen, Notice } from "./components/StatusPanel";
import { useIdentitySync, type IdentityCheck } from "./hooks/use-identity-sync";
import { useSignOut } from "./hooks/use-sign-out";
import { isProtectedPath, useIdentity } from "./identity";
import { identityErrorMessage } from "./messages";
import { SessionContext, type SessionState } from "./session";

type IdentityResult = ReturnType<typeof useIdentity>;

/**
 * While the identity is unknown, protected pages render only a status panel: a cached identity
 * must not keep old account content on screen during or after a failed re-check.
 */
function currentSession(identity: IdentityResult, check: IdentityCheck): SessionState {
  if (identity.isPending || check.status === "checking") {
    return { status: "checking" };
  }
  if (check.status === "unavailable") {
    return check;
  }
  if (identity.isError) {
    return { status: "unavailable", error: identity.error };
  }
  return { status: "ready", identity: identity.data ?? null };
}

export function AppShell() {
  const pathname = useRouterState({ select: (state) => state.location.pathname });
  const identity = useIdentity();
  const { check, verify } = useIdentitySync();
  const signOut = useSignOut();
  const session = currentSession(identity, check);
  const guarded = isProtectedPath(pathname);
  // Public pages keep their content: a failed identity check becomes a body notice, never a
  // header error, and the guarded panel stays the only prompt on guarded pages.
  const login = ["/login", "/register", "/forgot-password", "/activate-teacher"].includes(pathname);
  const publicFailure = !guarded && !login && session.status === "unavailable";

  return (
    <SessionContext.Provider value={session}>
      <div className="app">
        {login ? <LoginHeader /> : <AppHeader session={session} signOut={signOut} />}
        <main className="app-main">
          {publicFailure ? (
            <div className="notice notice-error app-notice" role="alert">
              {identityErrorMessage(session.error)}
              <button type="button" className="link-button" onClick={verify}>
                重试
              </button>
            </div>
          ) : null}
          {signOut.error ? <Notice tone="error">{signOut.error}</Notice> : null}
          {guarded && session.status === "checking" ? (
            <LoadingScreen label="正在确认登录状态…" />
          ) : guarded && session.status === "unavailable" ? (
            <IdentityFailure error={session.error} onRetry={verify} />
          ) : (
            <Outlet />
          )}
        </main>
        <SiteFooter />
      </div>
    </SessionContext.Provider>
  );
}
