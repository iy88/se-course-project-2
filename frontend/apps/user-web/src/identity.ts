import { queryOptions, useQuery, type QueryClient } from "@tanstack/react-query";
import { ApiError, parseQaRouteSearch, qaEntryHref, type components } from "@project2/api-client";
import { practiceSearch } from "./features/practice/navigation";
import { api } from "./api";
import { parseNetworkSearch } from "./features/semantic/route-search";

export type Identity = components["schemas"]["IdentityView"];
export type AccessLevel = components["schemas"]["AccessLevel"];

/** In-app destinations this SPA can restore after a sign-in. */
export type AppPath =
  | "/"
  | "/login"
  | "/forbidden"
  | "/dashboard"
  | "/semantic-network"
  | "/recent-browsing"
  | "/favorites"
  | "/practice-history"
  | "/mistakes"
  | `/practice/${string}`
  | "/account"
  | "/notifications"
  | "/feedback"
  | "/qa"
  | "/teacher/feedback"
  | "/teacher/maintenance"
  | `/feedback/${string}`
  | `/teacher/maintenance/${string}`
  | "/teacher"
  | "/teacher-qualification-applications"
  | `/teacher/courses/${string}`
  | `/teacher/courses/${string}/sections`
  | `/teacher/courses/${string}/sections/${string}`;

export type TeacherCoursePath =
  | { kind: "settings"; courseId: string }
  | { kind: "sections"; courseId: string }
  | { kind: "section"; courseId: string; sectionId: string };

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
export function entryPathOf(identity: Identity): "/dashboard" | "/account" {
  return canEnter(identity, "/dashboard") ? "/dashboard" : "/account";
}

const guestOnlyPaths: readonly string[] = ["/login", "/register", "/forgot-password"];
const publicPaths: readonly string[] = ["/", "/courses", "/questions", "/activate"];

export function normalizeEntryPath(pathname: string): string {
  return pathname.replace(/\/+$/, "") || "/";
}

const resourceId = /^[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}$/iu;
const sectionParam = /^[A-Za-z0-9._~-]+$/u;

function validSectionParam(value: string | undefined): value is string {
  return value !== undefined && value !== "." && value !== ".." && sectionParam.test(value);
}

/** Parses only the exact teacher course/section routes so dynamic deep links stay allowlisted. */
export function parseTeacherCoursePath(pathname: string): TeacherCoursePath | undefined {
  const normalized = normalizeEntryPath(pathname.split(/[?#]/u)[0] ?? "");
  const parts = normalized.split("/");
  if (parts[0] !== "" || parts[1] !== "teacher" || parts[2] !== "courses") return undefined;
  const courseId = parts[3];
  if (!courseId || !resourceId.test(courseId)) return undefined;
  if (parts.length === 4) return { kind: "settings", courseId };
  if (parts.length === 5 && parts[4] === "sections") return { kind: "sections", courseId };
  const sectionId = parts[5];
  if (parts.length === 6 && parts[4] === "sections" && validSectionParam(sectionId)) {
    return { kind: "section", courseId, sectionId };
  }
  return undefined;
}

export function parseFeedbackDetailPath(pathname: string): { feedbackId: string } | undefined {
  const normalized = normalizeEntryPath(pathname.split(/[?#]/u)[0] ?? "");
  const parts = normalized.split("/");
  if (parts.length !== 3 || parts[1] !== "feedback") return undefined;
  const feedbackId = parts[2];
  return feedbackId && resourceId.test(feedbackId) ? { feedbackId } : undefined;
}

export function parseMaintenanceDetailPath(pathname: string): { itemId: string } | undefined {
  const normalized = normalizeEntryPath(pathname.split(/[?#]/u)[0] ?? "");
  const parts = normalized.split("/");
  if (parts.length !== 4 || parts[1] !== "teacher" || parts[2] !== "maintenance") return undefined;
  const itemId = parts[3];
  return itemId && resourceId.test(itemId) ? { itemId } : undefined;
}

/** Paths that require a restored identity; the shell uses this to leave guarded content. */
export const protectedPaths: readonly AppPath[] = [
  "/forbidden",
  "/dashboard",
  "/semantic-network",
  "/recent-browsing",
  "/favorites",
  "/practice-history",
  "/mistakes",
  "/account",
  "/notifications",
  "/feedback",
  "/teacher/feedback",
  "/teacher/maintenance",
  "/teacher",
  "/teacher-qualification-applications",
];

export function isProtectedPath(pathname: string): boolean {
  const normalized = normalizeEntryPath(pathname.split(/[?#]/u)[0] ?? "");
  return (
    (protectedPaths as readonly string[]).includes(normalized) ||
    parseTeacherCoursePath(normalized) !== undefined ||
    parseFeedbackDetailPath(normalized) !== undefined ||
    parseMaintenanceDetailPath(normalized) !== undefined ||
    normalized.startsWith("/practice/") ||
    normalized.startsWith("/feedback/") ||
    normalized.startsWith("/teacher/maintenance/") ||
    normalized === "/qa" ||
    normalized.startsWith("/qa/")
  );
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

const studentEntry = (identity: Identity) => canUse(identity, "student");
const teacherEntry = (identity: Identity) => canUse(identity, "teacher");
const allowAnyAuthenticated = () => true;

const exactEntryRules: Record<string, (identity: Identity) => boolean> = {
  "/dashboard": studentEntry,
  "/semantic-network": studentEntry,
  "/recent-browsing": studentEntry,
  "/favorites": studentEntry,
  "/practice-history": studentEntry,
  "/mistakes": studentEntry,
  "/teacher-qualification-applications": studentEntry,
  "/feedback": studentEntry,
  "/teacher/feedback": (identity) => identity.accessLevel === "TEACHER",
  "/teacher/maintenance": teacherEntry,
  "/teacher": teacherEntry,
  "/account": allowAnyAuthenticated,
  "/notifications": allowAnyAuthenticated,
  "/forbidden": allowAnyAuthenticated,
};

function isQaEntryPath(normalized: string): boolean {
  return normalized === "/qa" || normalized.startsWith("/qa/");
}

export function canEnter(identity: Identity, path: string): boolean {
  const normalized = normalizeEntryPath(path.split(/[?#]/u)[0] ?? "");
  if (normalized.startsWith("/practice/"))
    return resourceId.test(normalized.slice("/practice/".length)) && studentEntry(identity);
  if (parseTeacherCoursePath(normalized)) {
    return canUse(identity, "teacher");
  }
  if (parseFeedbackDetailPath(normalized)) {
    return canUse(identity, "student");
  }
  if (parseMaintenanceDetailPath(normalized) || isQaEntryPath(normalized)) {
    return true;
  }
  const rule = exactEntryRules[normalized];
  if (rule) return rule(identity);
  return publicPaths.includes(normalized);
}

/**
 * Restores only a same-origin, in-app target the identity may open. Anything else (external URL,
 * unknown route, refused capability) falls back to the identity's own entry path.
 */
export function resolvePostLoginPath(identity: Identity, requested: string | undefined): string {
  const withoutHash = requested ? (requested.split("#", 1)[0] ?? "") : "";
  const queryIndex = withoutHash.indexOf("?");
  const target =
    queryIndex < 0
      ? normalizeEntryPath(withoutHash)
      : normalizeEntryPath(withoutHash.slice(0, queryIndex));
  if (target && isProtectedPath(target)) {
    if (!canEnter(identity, target)) return "/forbidden";
    if (queryIndex >= 0)
      return restoreQuery(target, new URLSearchParams(withoutHash.slice(queryIndex + 1)));
    return target;
  }
  return entryPathOf(identity);
}

function restoreQuery(target: string, params: URLSearchParams) {
  const query = Object.fromEntries(params.entries());
  if (target.startsWith("/practice/")) return targetPath(target, practiceSearch(query));
  if (target === "/qa") return qaEntryHref(parseQaRouteSearch(query));
  if (target === "/semantic-network") return targetPath(target, parseNetworkSearch(query));
  if (parseMaintenanceDetailPath(target)) {
    const transferId = params.get("transferId");
    if (transferId && resourceId.test(transferId))
      return `${target}?transferId=${encodeURIComponent(transferId)}`;
  }
  return target;
}

/** Address of the guarded entry a visitor asked for, keeping list/detail query parameters. */
export function targetPath(pathname: string, search: Record<string, unknown>): string {
  const params = new URLSearchParams();
  for (const [key, value] of Object.entries(search)) {
    if (typeof value === "string" || typeof value === "number") {
      params.set(key, String(value));
    }
  }
  const query = params.toString();
  return query === "" ? pathname : `${pathname}?${query}`;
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
  queryClient.removeQueries({ queryKey: ["notifications"] });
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
