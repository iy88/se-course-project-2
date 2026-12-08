import { queryOptions, useQuery, type QueryClient } from "@tanstack/react-query";
import { ApiError, type components } from "@project2/api-client";
import { api } from "./api";

export type Identity = components["schemas"]["IdentityView"];
export type AccessLevel = components["schemas"]["AccessLevel"];

/** In-app destinations this SPA can restore after a sign-in. */
export type AppPath =
  | "/"
  | "/login"
  | "/dashboard"
  | "/account"
  | "/teacher"
  | "/pending"
  | "/teacher-qualification-applications";

export type Capability = "student" | "teacher";

// Capabilities follow the published accessLevel contract. They are never derived from `role`:
// the server decides the level and the client only maps the resulting level to entry rules.
const capabilitiesByAccessLevel: Record<AccessLevel, readonly Capability[]> = {
  STUDENT: ["student"],
  PENDING_TEACHER: [],
  TEACHER: ["student", "teacher"],
  ADMIN: ["student", "teacher"],
};

export function canUse(identity: Identity, capability: Capability): boolean {
  return capabilitiesByAccessLevel[identity.accessLevel].includes(capability);
}

/** The first in-app destination the identity may open; used when a requested target is refused. */
export function entryPathOf(identity: Identity): AppPath {
  return identity.accessLevel === "PENDING_TEACHER" ? "/pending" : "/dashboard";
}

const publicPaths: readonly AppPath[] = ["/", "/login"];

export function normalizeEntryPath(pathname: string): string {
  return pathname.replace(/\/+$/, "") || "/";
}

/** Paths that require a restored identity; the shell uses this to leave guarded content. */
export const protectedPaths: readonly AppPath[] = [
  "/dashboard",
  "/account",
  "/teacher",
  "/pending",
  "/teacher-qualification-applications",
];

export function isProtectedPath(
  pathname: string,
): pathname is
  | "/dashboard"
  | "/account"
  | "/teacher"
  | "/pending"
  | "/teacher-qualification-applications" {
  return (protectedPaths as readonly string[]).includes(pathname);
}

export function canEnter(identity: Identity, path: AppPath): boolean {
  switch (path) {
    case "/dashboard":
    case "/account":
    case "/teacher-qualification-applications":
      return canUse(identity, "student");
    case "/teacher":
      return canUse(identity, "teacher");
    case "/pending":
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
  if (target && isProtectedPath(target) && canEnter(identity, target)) {
    return target;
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

/** Drops every cached view that was loaded with the signed-in identity. */
export function clearProtectedCaches(queryClient: QueryClient) {
  queryClient.removeQueries({ queryKey: [protectedQueryRoot] });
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
