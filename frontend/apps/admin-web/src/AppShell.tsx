import { useQuery } from "@tanstack/react-query";
import { Outlet, useRouterState } from "@tanstack/react-router";
import { SiteFooter } from "@project2/ui/site-footer";
import type { ReactElement } from "react";
import { AppHeader } from "./components/AppHeader";
import { IdentityFailure } from "./components/IdentityFailure";
import { LoadingScreen } from "./components/StatusPanel";
import { useIdentitySync, type IdentityCheck } from "./hooks/use-identity-sync";
import { useSignOut } from "./hooks/use-sign-out";
import {
  identityQuery,
  isAdministrator,
  isCenteredPath,
  isPublicPath,
  type Identity,
} from "./identity";
import { SessionContext, sessionIdentity, type SessionState } from "./session";

type IdentityResult = {
  isPending: boolean;
  isError: boolean;
  error: unknown;
  data: Identity | null | undefined;
};

/**
 * While the identity is unknown, guarded pages render only a status panel: a cached identity must
 * not keep management content on screen during or after a failed re-check.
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

function guardedBody(session: SessionState, retry: () => void): ReactElement {
  if (session.status === "checking") {
    return <LoadingScreen label="正在确认登录状态…" />;
  }
  if (session.status === "unavailable") {
    return <IdentityFailure error={session.error} onRetry={retry} />;
  }
  return <Outlet />;
}

export function AppShell() {
  const pathname = useRouterState({ select: (state) => state.location.pathname });
  const noMatch = useRouterState({ select: (state) => state.matches[0]?._notFound === true });
  const identityResult = useQuery(identityQuery);
  const { check, verify } = useIdentitySync();
  const signOut = useSignOut();
  const session = currentSession(identityResult, check);
  const identity = sessionIdentity(session);

  return (
    <SessionContext.Provider value={session}>
      <div className="app">
        <AppHeader
          identity={identity}
          administrator={identity !== null && isAdministrator(identity)}
          pathname={pathname}
          signOut={signOut}
        />
        <main
          className={
            noMatch
              ? "app-main not-found-main"
              : isCenteredPath(pathname)
                ? "app-main app-main-center"
                : "app-main"
          }
        >
          {noMatch || isPublicPath(pathname) ? <Outlet /> : guardedBody(session, verify)}
        </main>
        <SiteFooter />
      </div>
    </SessionContext.Provider>
  );
}
