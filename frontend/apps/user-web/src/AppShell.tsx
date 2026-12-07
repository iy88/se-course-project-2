import { Outlet } from "@tanstack/react-router";
import { AppHeader } from "./components/AppHeader";
import { Notice } from "./components/StatusPanel";
import { useIdentitySync } from "./hooks/use-identity-sync";
import { useSignOut } from "./hooks/use-sign-out";
import { useIdentity } from "./identity";

export function AppShell() {
  const identity = useIdentity();
  const signOut = useSignOut();
  useIdentitySync();

  return (
    <div className="app">
      <AppHeader
        identity={identity.data ?? null}
        identityPending={identity.isPending}
        identityError={identity.isError ? identity.error : undefined}
        onRetryIdentity={() => void identity.refetch()}
        signOut={signOut}
      />
      {signOut.error ? <Notice tone="error">{signOut.error}</Notice> : null}
      <main className="app-main">
        <Outlet />
      </main>
    </div>
  );
}
