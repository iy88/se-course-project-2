import { parseCourseReadingPath } from "@project2/api-client";
import { useQueryClient } from "@tanstack/react-query";
import { useRouter } from "@tanstack/react-router";
import { useCallback, useEffect, useRef, useState } from "react";
import { setUnauthorizedHandler } from "../api";
import {
  clearProtectedCaches,
  identityQuery,
  identityQueryKey,
  isProtectedPath,
  normalizeEntryPath,
  sameSession,
  subscribeIdentityEvents,
  type Identity,
} from "../identity";
import { clearReadingCaches } from "../reading/section-cache";

export type IdentityCheck =
  | { status: "idle" }
  | { status: "checking" }
  | { status: "unavailable"; error: unknown };

/**
 * Keeps this tab consistent with the session: a 401 from any request drops the local identity,
 * and another tab's sign-in or sign-out triggers a fresh server check instead of a local guess.
 * While that check runs, or when it fails without a 401, the identity is unknown: the shell keeps
 * protected content hidden and the failure is never treated as a sign-out.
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
      clearReadingCaches();
      const path = normalizeEntryPath(router.state.location.pathname);
      if (isProtectedPath(path) || parseCourseReadingPath(path)) {
        void router.navigate({ to: "/login", search: { redirect: path } });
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
      // Another tab can replace the session without a sign-out this tab ever sees, so data of
      // the previous account or session is dropped, like it is on a 401 and on a sign-out.
      clearProtectedCaches(queryClient);
    }
    // Prefetched bodies belong to the account that loaded them; an account switch drops them.
    if (previous?.accountId !== next?.accountId) {
      clearReadingCaches();
    }
    // A changed access level may change the allowed entry, and a 401 must reach the login page.
    await router.invalidate().catch(() => undefined);
    if (run === latestCheck.current) {
      setCheck({ status: "idle" });
    }
  }, [queryClient, router]);

  useEffect(
    () =>
      subscribeIdentityEvents((event) => {
        const current = queryClient.getQueryData<Identity | null>(identityQueryKey);
        const stale =
          event.type === "signed-out" &&
          current !== null &&
          current !== undefined &&
          Date.parse(current.session.issuedAt) > Date.parse(event.issuedAt);
        if (stale) {
          return;
        }
        void verify();
      }),
    [queryClient, verify],
  );

  return { check, verify };
}
