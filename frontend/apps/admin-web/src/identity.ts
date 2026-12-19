import { queryOptions, type QueryClient } from "@tanstack/react-query";
import { ApiError, type components } from "@project2/api-client";
import { api } from "./api";

export type Identity = components["schemas"]["IdentityView"];
export type AccessLevel = components["schemas"]["AccessLevel"];

export const identityQueryKey = ["identity"] as const;

/**
 * The server is the only source of the current identity. A 401 means "anonymous", which is a
 * normal result, while a dependency failure stays an error so the shell can keep the guard closed.
 */
export const identityQuery = queryOptions({
  queryKey: identityQueryKey,
  queryFn: async (): Promise<Identity | null> => {
    try {
      return await api.account.session();
    } catch (error) {
      if (error instanceof ApiError && error.status === 401) {
        return null;
      }
      throw error;
    }
  },
  retry: false,
  staleTime: 30_000,
});

export const entryContextQuery = queryOptions({
  queryKey: ["account", "entry-context"] as const,
  queryFn: () => api.account.entryContext(),
  retry: false,
  staleTime: 60_000,
});

/**
 * Only the published `accessLevel` grants the admin entry. `role` is the base identity and must not
 * be compared with the access level, so no branch here reads it.
 */
export function isAdministrator(identity: Identity): boolean {
  return identity.accessLevel === "ADMIN";
}

/** Pages that render without an authenticated administrator. */
const publicPaths = ["/sign-in", "/forgot-password", "/activate"] as const;
const centeredPaths = ["/sign-in", "/forgot-password", "/activate", "/forbidden"] as const;

export function isPublicPath(pathname: string): boolean {
  return (publicPaths as readonly string[]).includes(pathname.replace(/\/$/u, ""));
}

export function isCenteredPath(pathname: string): boolean {
  return (centeredPaths as readonly string[]).includes(pathname.replace(/\/$/u, ""));
}

export const protectedQueryRoot = "protected";

/** Cache key root for every view that was loaded while an administrator was signed in. */
export function protectedQueryKey(...segments: readonly (string | number | object)[]) {
  return [protectedQueryRoot, ...segments] as const;
}

/** Drops every cached view that was loaded with the signed-in identity. */
export function clearProtectedCaches(queryClient: QueryClient) {
  queryClient.removeQueries({ queryKey: [protectedQueryRoot] });
  queryClient.removeQueries({ queryKey: ["notifications"] });
}

/** True when both identities are the same account of the same session. */
export function sameSession(
  left: Identity | null | undefined,
  right: Identity | null | undefined,
): boolean {
  return (
    left != null &&
    right != null &&
    left.accountId === right.accountId &&
    left.session.issuedAt === right.session.issuedAt
  );
}

export type IdentityEvent = { type: "signed-in" | "signed-out"; issuedAt: string };

const identityChannelName = "p2-identity";

/** Tells other same-origin tabs that the session behind `issuedAt` changed. */
export function publishIdentityEvent(event: IdentityEvent) {
  if (typeof BroadcastChannel === "undefined") {
    return;
  }
  const channel = new BroadcastChannel(identityChannelName);
  channel.postMessage(event);
  channel.close();
}

export function subscribeIdentityEvents(listener: (event: IdentityEvent) => void): () => void {
  if (typeof BroadcastChannel === "undefined") {
    return () => undefined;
  }
  const channel = new BroadcastChannel(identityChannelName);
  channel.onmessage = (message: MessageEvent<unknown>) => {
    const event: unknown = message.data;
    if (
      typeof event === "object" &&
      event !== null &&
      "type" in event &&
      "issuedAt" in event &&
      (event.type === "signed-in" || event.type === "signed-out") &&
      typeof event.issuedAt === "string"
    ) {
      listener({ type: event.type, issuedAt: event.issuedAt });
    }
  };
  return () => {
    channel.close();
  };
}

/**
 * A sign-out announced for a session older than the one this tab already holds is stale: the tab
 * re-authenticated after the message was published, so the message must not clear it.
 */
export function isStaleSignOut(
  event: IdentityEvent,
  current: Identity | null | undefined,
): boolean {
  if (event.type !== "signed-out" || !current) {
    return false;
  }
  return Date.parse(current.session.issuedAt) > Date.parse(event.issuedAt);
}
