import { parseCourseReadingPath, parseQaPath } from "@project2/api-client";
import { Outlet, useMatch, useRouterState } from "@tanstack/react-router";
import { SiteFooter } from "@project2/ui/site-footer";
import { AppHeader } from "./components/AppHeader";
import { IdentityFailure, PublicIdentityNotice } from "./components/IdentityFailure";
import { LoadingScreen } from "./components/StatusPanel";
import { useIdentitySync, type IdentityCheck } from "./hooks/use-identity-sync";
import { useSignOut } from "./hooks/use-sign-out";
import { isGuestOnlyPath, isProtectedPath, normalizeEntryPath, useIdentity } from "./identity";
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

function mainClassName(noMatch: boolean, qaWorkspace: boolean, accountEntry: boolean): string {
  if (noMatch) return "app-main not-found-main";
  if (qaWorkspace) return "app-main qa-layout";
  if (accountEntry) return "app-main auth-main";
  return "app-main";
}

export function AppShell() {
  const pathname = useRouterState({
    select: (state) => normalizeEntryPath(state.location.pathname),
  });
  const noMatch = useMatch({ from: "/$", shouldThrow: false }) !== undefined;
  const identity = useIdentity();
  const { check, verify } = useIdentitySync();
  const signOut = useSignOut();
  const session = currentSession(identity, check);
  const guarded =
    !noMatch && (isProtectedPath(pathname) || Boolean(parseCourseReadingPath(pathname)));
  // Public pages keep their content: a failed identity check becomes a body notice, never a
  // header error, and the guarded panel stays the only prompt on guarded pages.
  const accountEntry =
    isGuestOnlyPath(pathname) || pathname === "/activate" || pathname === "/forbidden";
  const publicFailure = !noMatch && !guarded && !accountEntry && session.status === "unavailable";
  const qaWorkspace = parseQaPath(pathname) !== undefined;

  return (
    <SessionContext.Provider value={session}>
      <div className="app">
        <AppHeader session={session} signOut={signOut} />
        <main className={mainClassName(noMatch, qaWorkspace, accountEntry)}>
          {publicFailure ? <PublicIdentityNotice error={session.error} onRetry={verify} /> : null}
          {guarded && session.status === "checking" ? (
            <LoadingScreen label="正在确认登录状态…" />
          ) : guarded && session.status === "unavailable" ? (
            <IdentityFailure error={session.error} onRetry={verify} />
          ) : (
            <Outlet />
          )}
        </main>
        {qaWorkspace ? null : <SiteFooter />}
      </div>
    </SessionContext.Provider>
  );
}
