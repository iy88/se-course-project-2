import { Outlet, useRouterState } from "@tanstack/react-router";
import { AppHeader } from "./components/AppHeader";
import { IdentityFailure } from "./components/IdentityFailure";
import { LoadingScreen, Notice } from "./components/StatusPanel";
import { useIdentitySync, type IdentityCheck } from "./hooks/use-identity-sync";
import { useSignOut } from "./hooks/use-sign-out";
import { isProtectedPath, useIdentity } from "./identity";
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

  return (
    <SessionContext.Provider value={session}>
      <div className="app">
        <AppHeader session={session} onRetryIdentity={verify} signOut={signOut} />
        {signOut.error ? <Notice tone="error">{signOut.error}</Notice> : null}
        <main className="app-main">
          {guarded && session.status === "checking" ? (
            <LoadingScreen label="正在确认登录状态…" />
          ) : guarded && session.status === "unavailable" ? (
            <IdentityFailure error={session.error} onRetry={verify} />
          ) : (
            <Outlet />
          )}
        </main>
      </div>
    </SessionContext.Provider>
  );
}
