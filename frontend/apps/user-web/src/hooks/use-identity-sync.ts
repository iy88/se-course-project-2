import { useQueryClient } from "@tanstack/react-query";
import { useRouter } from "@tanstack/react-router";
import { useEffect } from "react";
import { setUnauthorizedHandler } from "../api";
import {
  clearProtectedCaches,
  identityQueryKey,
  isProtectedPath,
  subscribeIdentityEvents,
  type Identity,
} from "../identity";

/**
 * Keeps this tab consistent with the session: a 401 from any request drops the local identity,
 * and another tab's sign-in or sign-out triggers a fresh server check instead of a local guess.
 */
export function useIdentitySync() {
  const router = useRouter();
  const queryClient = useQueryClient();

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
}
