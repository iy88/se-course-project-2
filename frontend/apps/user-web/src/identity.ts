import { queryOptions, useQuery, type QueryClient } from "@tanstack/react-query";
import { ApiError, type components } from "@project2/api-client";
import { api } from "./api";

export type Identity = components["schemas"]["IdentityView"];
export type AccessLevel = components["schemas"]["AccessLevel"];

/** In-app destinations this SPA can restore after a sign-in. */
export type AppPath =
  | "/"
  | "/login"
  | "/forbidden"
  | "/dashboard"
  | "/account"
  | "/teacher"
  | "/teacher-qualification-applications";

export type Capability = "student" | "teacher";

// Capabilities follow the published accessLevel contract. They are never derived from `role`:
// the server decides the level and the client only maps the resulting level to entry rules.
const capabilitiesByAccessLevel: Record<AccessLevel, readonly Capability[]> = {
  STUDENT: ["student"],
  PENDING_TEACHER: ["student"],
  TEACHER: ["student", "teacher"],
  ADMIN: ["student", "teacher"],
};

export function canUse(identity: Identity, capability: Capability): boolean {
  return capabilitiesByAccessLevel[identity.accessLevel].includes(capability);
}

/** The first in-app destination the identity may open; used when a requested target is refused. */
export function entryPathOf(identity: Identity): AppPath {
  return canEnter(identity, "/dashboard") ? "/dashboard" : "/account";
}

const guestOnlyPaths: readonly string[] = ["/login", "/register", "/forgot-password"];
const publicPaths: readonly string[] = ["/", "/courses", "/questions", "/activate"];

export function normalizeEntryPath(pathname: string): string {
  return pathname.replace(/\/+$/, "") || "/";
}

/** Paths that require a restored identity; the shell uses this to leave guarded content. */
export const protectedPaths: readonly AppPath[] = [
  "/forbidden",
  "/dashboard",
  "/account",
  "/teacher",
  "/teacher-qualification-applications",
];

export function isProtectedPath(
  pathname: string,
): pathname is
  | "/forbidden"
  | "/dashboard"
  | "/account"
  | "/teacher"
  | "/teacher-qualification-applications" {
  return (protectedPaths as readonly string[]).includes(pathname);
}

export function isGuestOnlyPath(pathname: string): boolean {
  return guestOnlyPaths.includes(pathname);
}

export function isPublicPath(pathname: string): boolean {
  return publicPaths.includes(pathname);
}

export function hasFullAccess(identity: Identity): boolean {
  return canUse(identity, "student") && canUse(identity, "teacher");
}

export function canEnter(identity: Identity, path: AppPath): boolean {
  switch (path) {
    case "/dashboard":
      return canUse(identity, "student");
    case "/teacher-qualification-applications":
      return canUse(identity, "student");
    case "/teacher":
      return canUse(identity, "teacher");
    case "/account":
    case "/forbidden":
      return true;
    default:
      return publicPaths.includes(path);
  }
}

/**
 * Restores only a same-origin, in-app target the identity may open. Anything else (external URL,
 * unknown route, refused capability) falls back to the identity's own entry path.
 */
export function resolvePostLoginPath(identity: Identity, requested: string | undefined): AppPath {
  const target = requested ? normalizeEntryPath(requested.split("?")[0]) : undefined;
  if (target && isProtectedPath(target)) {
    return canEnter(identity, target) ? target : "/forbidden";
  }
  return entryPathOf(identity);
}

export const identityQueryKey = ["identity"] as const;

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

export function useIdentity() {
  return useQuery(identityQuery);
}

const protectedQueryRoot = "protected";

/**
 * Drops every cached view that was loaded with the signed-in identity, together with the public
 * course search results. Search results are scoped to the identity and filters that produced them,
 * so they must not survive a session change in this tab.
 */
export function clearProtectedCaches(queryClient: QueryClient) {
  queryClient.removeQueries({ queryKey: [protectedQueryRoot] });
  queryClient.removeQueries({ queryKey: ["public", "course-search"] });
  queryClient.removeQueries({ queryKey: ["public", "course-directory"] });
}

/**
 * Key of a query whose data belongs to one signed-in session. The account and the issue time of
 * its session are part of the key, so the data never reaches another session, and
 * `clearProtectedCaches` removes it.
 */
export function protectedQueryKey(identity: Identity, ...key: readonly unknown[]): unknown[] {
  return [protectedQueryRoot, identity.accountId, identity.session.issuedAt, ...key];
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
    const event = message.data;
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
