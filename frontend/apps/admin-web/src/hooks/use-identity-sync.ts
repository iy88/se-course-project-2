import { useQueryClient } from "@tanstack/react-query";
import { useRouter } from "@tanstack/react-router";
import { useCallback, useEffect, useRef, useState } from "react";
import { setUnauthorizedHandler } from "../api";
import {
  clearProtectedCaches,
  identityQuery,
  identityQueryKey,
  isPublicPath,
  isStaleSignOut,
  sameSession,
  subscribeIdentityEvents,
  type Identity,
} from "../identity";

export type IdentityCheck =
  | { status: "idle" }
  | { status: "checking" }
  | { status: "unavailable"; error: unknown };

/**
 * Keeps this tab consistent with the session: a 401 from any request drops the local identity, and
 * another tab's sign-in or sign-out triggers a fresh server check instead of a local guess. While
 * that check runs, or when it fails without a 401, the identity is unknown: guarded content stays
 * hidden and a dependency failure is never reported as a sign-out.
 */
export function useIdentitySync() {
  const router = useRouter();
  const queryClient = useQueryClient();
  const [check, setCheck] = useState<IdentityCheck>({ status: "idle" });
  const latestCheck = useRef(0);

  useEffect(() => {
    setUnauthorizedHandler(() => {
      queryClient.setQueryData(identityQueryKey, null);
      clearProtectedCaches(queryClient);
      const path = router.state.location.pathname;
      if (!isPublicPath(path)) {
        void router.navigate({ to: "/sign-in", search: { redirect: path } });
      }
    });
    return () => {
      setUnauthorizedHandler(undefined);
    };
  }, [queryClient, router]);

  /** Re-checks the session against the server and re-runs the route guards with the result. */
  const verify = useCallback(async () => {
    const run = latestCheck.current + 1;
    latestCheck.current = run;
    setCheck({ status: "checking" });
    const previous = queryClient.getQueryData<Identity | null>(identityQueryKey);

    let next: Identity | null;
    try {
      next = await queryClient.fetchQuery({ ...identityQuery, staleTime: 0 });
    } catch (error) {
      if (run !== latestCheck.current) {
        return;
      }
      clearProtectedCaches(queryClient);
      // The cached identity is no longer trustworthy; a later guard refetch must ask the server.
      queryClient.invalidateQueries({ queryKey: identityQueryKey, refetchType: "none" });
      setCheck({ status: "unavailable", error });
      return;
    }
    if (run !== latestCheck.current) {
      return;
    }

    if (!sameSession(previous, next)) {
      clearProtectedCaches(queryClient);
    }
    // A changed access level may change the allowed entry, and a 401 must reach the sign-in page.
    await router.invalidate().catch(() => undefined);
    if (run === latestCheck.current) {
      setCheck({ status: "idle" });
    }
  }, [queryClient, router]);

  useEffect(
    () =>
      subscribeIdentityEvents((event) => {
        const current = queryClient.getQueryData<Identity | null>(identityQueryKey);
        // A late sign-out for a session this tab already replaced must not clear the new identity.
        if (isStaleSignOut(event, current)) {
          return;
        }
        void verify();
      }),
    [queryClient, verify],
  );

  useEffect(() => {
    const onFocus = () => {
      void verify();
    };
    const onPageShow = (event: PageTransitionEvent) => {
      if (event.persisted) {
        void verify();
      }
    };
    window.addEventListener("focus", onFocus);
    window.addEventListener("pageshow", onPageShow);
    return () => {
      window.removeEventListener("focus", onFocus);
      window.removeEventListener("pageshow", onPageShow);
    };
  }, [verify]);

  return { check, verify };
}
