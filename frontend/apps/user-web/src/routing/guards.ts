import type { QueryClient } from "@tanstack/react-query";
import { redirect } from "@tanstack/react-router";
import { canEnter, identityQuery, type Identity } from "../identity";

/**
 * Waits for the identity check and only then lets a guarded route render. An anonymous visitor is
 * sent to the sign-in page with the requested in-app target; a failing check throws so the route
 * shows its retry state instead of guarded content.
 */
export async function requireIdentity(
  queryClient: QueryClient,
  pathname: string,
): Promise<Identity> {
  const identity = await queryClient.ensureQueryData(identityQuery);
  if (!identity) {
    throw redirect({ to: "/login", search: { redirect: pathname } });
  }
  return identity;
}

export async function requireGuest(queryClient: QueryClient): Promise<void> {
  const identity = await queryClient.ensureQueryData(identityQuery);
  if (identity) {
    throw redirect({ to: "/" });
  }
}

export async function requireEntry(
  queryClient: QueryClient,
  target: string,
  path: Parameters<typeof canEnter>[1],
): Promise<Identity> {
  const identity = await requireIdentity(queryClient, target);
  if (!canEnter(identity, path)) {
    throw redirect({ to: "/forbidden" });
  }
  return identity;
}
