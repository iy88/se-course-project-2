import { Link, Outlet, useRouter } from "@tanstack/react-router";
import { useMutation, useQueryClient } from "@tanstack/react-query";
import { useEffect, useState } from "react";
import { api, setUnauthorizedHandler } from "./api";
import {
  canUse,
  clearProtectedCaches,
  identityQueryKey,
  isProtectedPath,
  publishIdentityEvent,
  subscribeIdentityEvents,
  useIdentity,
  type Identity,
} from "./identity";
import { identityErrorMessage, signOutErrorMessage } from "./messages";
import { Notice } from "./components/StatusPanel";

export function AppShell() {
  const router = useRouter();
  const queryClient = useQueryClient();
  const identity = useIdentity();
  const [signOutError, setSignOutError] = useState<string | undefined>(undefined);

  const signOut = useMutation({
    mutationFn: () => api.account.signOut(),
    onSuccess: () => {
      const current = queryClient.getQueryData<Identity | null>(identityQueryKey);
      queryClient.setQueryData(identityQueryKey, null);
      clearProtectedCaches(queryClient);
      queryClient.removeQueries({ queryKey: ["account", "entry-context"] });
      if (current) {
        publishIdentityEvent({ type: "signed-out", issuedAt: current.session.issuedAt });
      }
      setSignOutError(undefined);
      void router.navigate({ to: "/" });
    },
    onError: (error) => {
      // A failed sign-out is not reported as success: the identity stays until the server answers.
      setSignOutError(signOutErrorMessage(error));
    },
  });

  // One place drops the identity when any business request reports an expired session.
  useEffect(() => {
    setUnauthorizedHandler(() => {
      queryClient.setQueryData(identityQueryKey, null);
      clearProtectedCaches(queryClient);
      const path = router.state.location.pathname;
      if (isProtectedPath(path)) {
        void router.navigate({ to: "/login", search: { redirect: path } });
      }
    });
    return () => {
      setUnauthorizedHandler(undefined);
    };
  }, [queryClient, router]);

  // Re-verify instead of trusting another tab: the server answers whether this tab still has a
  // session, and a late broadcast from an older session is ignored.
  useEffect(
    () =>
      subscribeIdentityEvents((event) => {
        const current = queryClient.getQueryData<Identity | null>(identityQueryKey);
        if (
          event.type === "signed-out" &&
          current &&
          Date.parse(current.session.issuedAt) > Date.parse(event.issuedAt)
        ) {
          return;
        }
        void queryClient.invalidateQueries({ queryKey: identityQueryKey }).then(() => {
          const next = queryClient.getQueryData<Identity | null>(identityQueryKey);
          if (next) {
            return;
          }
          clearProtectedCaches(queryClient);
          const path = router.state.location.pathname;
          if (isProtectedPath(path)) {
            void router.navigate({ to: "/login", search: { redirect: path } });
          }
        });
      }),
    [queryClient, router],
  );

  const signedIn = identity.data ?? null;

  return (
    <div className="app">
      <header className="app-header">
        <Link to="/" className="brand">
          教学资料平台
        </Link>
        <nav aria-label="主导航" className="nav">
          <Link to="/" activeOptions={{ exact: true }}>
            首页
          </Link>
          {signedIn ? (
            <>
              {canUse(signedIn, "student") ? <Link to="/account">我的空间</Link> : null}
              {canUse(signedIn, "teacher") ? <Link to="/teacher">教师工作区</Link> : null}
              {signedIn.accessLevel === "PENDING_TEACHER" ? (
                <Link to="/pending">待批状态</Link>
              ) : null}
            </>
          ) : (
            <Link to="/login" search={{}}>
              登录
            </Link>
          )}
        </nav>
        <div className="account-bar">
          {identity.isPending ? <span className="muted">正在确认登录状态…</span> : null}
          {signedIn ? (
            <>
              <span className="account-name">{signedIn.displayName}</span>
              <button type="button" onClick={() => signOut.mutate()} disabled={signOut.isPending}>
                {signOut.isPending ? "正在退出…" : "退出登录"}
              </button>
            </>
          ) : null}
          {identity.isError ? (
            <span className="notice notice-error" role="alert">
              {identityErrorMessage(identity.error)}
              <button type="button" onClick={() => void identity.refetch()} className="link-button">
                重试
              </button>
            </span>
          ) : null}
        </div>
      </header>
      {signOutError ? <Notice tone="error">{signOutError}</Notice> : null}
      <main className="app-main">
        <Outlet />
      </main>
    </div>
  );
}
