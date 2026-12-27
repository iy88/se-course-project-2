import {
  useIsMutating,
  useQuery,
  useQueryClient,
  type UseQueryOptions,
} from "@tanstack/react-query";
import {
  type CourseSearchPage,
  normalizeCourseKeyword,
  normalizeCourseTagIds,
} from "@project2/api-client";
import { useEffect, useId, useRef, useState } from "react";
import { api } from "../api";
import type { CourseCardModel } from "../components/CourseCard";
import { protectedQueryKey, type Identity } from "../identity";
import { sessionIdentity, useSessionState } from "../session";
import { signOutMutationKey } from "./use-sign-out";

const SEARCH_LIMIT = 12;

export type CourseSearchResponse = {
  items: CourseCardModel[];
  nextCursor?: string;
  total?: number;
  hasNext?: boolean;
  page?: number;
  size?: number;
  indexVersion?: string;
  pageResetReason?: CourseSearchPage<CourseCardModel>["pageResetReason"];
};

type CourseSearchInput = {
  category?: string;
  keyword: string;
  tagIds: readonly string[];
};

type Paging = { scope: string | null; page: number; cursorStack: string[]; visit: number };

type KeywordResultsInput = {
  identity: Identity | null;
  scope: string | null;
  epoch: number;
  searchInstance: string;
  visit: number;
  page: number;
  category?: string;
  keyword: string;
  tagIds: readonly string[];
  enabled: boolean;
  onPageSync: (page: number) => void;
};

type DirectoryResultsInput = {
  identity: Identity | null;
  scope: string | null;
  epoch: number;
  page: number;
  cursor?: string;
  category?: string;
  tagIds: readonly string[];
  enabled: boolean;
};

export function useCourseSearch({ category, keyword, tagIds }: CourseSearchInput) {
  const session = useSessionState();
  const identity = sessionIdentity(session);
  const sessionReady = session.status === "ready";
  // The sign-out clears the identity before the router leaves the page. While it is in flight,
  // no directory or keyword request may start with the removed identity's filters.
  const signingOut = useIsMutating({ mutationKey: signOutMutationKey, exact: true }) > 0;
  const normalizedKeyword = normalizeCourseKeyword(keyword);
  const keywordSearch = normalizedKeyword.length > 0;
  const sortedTagIds = normalizeCourseTagIds(tagIds);
  // Paging belongs to one identity and one set of filters, and follows a change of either at once.
  const scope = sessionReady
    ? searchScope(identity, category, normalizedKeyword, sortedTagIds)
    : null;
  const epoch = useScopeEpoch(scope);
  const pagingScope = scope === null ? null : `${scope}\u0000${epoch}`;
  const paging = usePaging(pagingScope);
  const searchInstance = useId();
  const keywordResults = useKeywordResults({
    identity,
    scope,
    epoch,
    searchInstance,
    visit: paging.visit,
    page: paging.page,
    category,
    keyword: normalizedKeyword,
    tagIds: sortedTagIds,
    enabled: sessionReady && keywordSearch && !signingOut,
    onPageSync: paging.syncPage,
  });
  const directoryResults = useDirectoryResults({
    identity,
    scope,
    epoch,
    page: paging.page,
    cursor: paging.cursor,
    category,
    tagIds: sortedTagIds,
    enabled: sessionReady && !keywordSearch && !signingOut,
  });
  const categories = useQuery({
    queryKey: ["course-categories"],
    queryFn: () => api.courses.categories(),
    staleTime: 60_000,
  });
  const results = keywordSearch ? keywordResults : directoryResults;
  const selectedCategory = categories.data?.items.find((item) => item.categoryId === category);
  const items = sessionReady ? (results.data?.items ?? []) : [];
  const total = results.data?.total;
  const nextCursor = !keywordSearch && !identity ? results.data?.nextCursor : undefined;
  const summary = searchSummary(keywordSearch, total, identity !== null, items.length);
  // A cursor-only directory knows just one forward page: the cursor it already received. Keyword
  // searches and signed-in directories publish their reachable range, so any valid page can be
  // requested directly. A stale keyword page is answered with page 1, so the response page wins
  // until the paging state follows it.
  const page = results.data?.page ?? paging.page;
  const lastPage = lastPageOf(keywordSearch || identity !== null, total, page, nextCursor);

  return {
    sessionStatus: session.status,
    anonymous: sessionReady && !identity && !signingOut,
    categories: categories.data?.items,
    selectedCategory,
    results,
    items,
    summary,
    page,
    lastPage,
    nextCursor,
    goTo: paging.goTo,
  };
}

/**
 * Page and cursor stack of the search. A new scope starts at its first page in the same render
 * that sees the scope, so no request leaves with the position of the scope the user just left.
 * While the identity is unknown the previous position is kept but not used.
 */
function usePaging(scope: string | null) {
  const first: Paging = { scope, page: 1, cursorStack: [], visit: 0 };
  const [paging, setPaging] = useState<Paging>(first);
  if (scope !== null && paging.scope !== scope) {
    setPaging(first);
  }
  const current = paging.scope === scope ? paging : first;
  return {
    page: current.page,
    cursor: current.cursorStack.at(-1),
    visit: current.visit,
    goTo(target: number, forward: string[]) {
      const stack = current.cursorStack;
      const cursorStack =
        target < current.page
          ? stack.slice(0, target - 1)
          : stack.concat(forward.slice(0, target - current.page));
      setPaging({ scope, page: target, cursorStack, visit: current.visit + 1 });
    },
    // A response can move the requested page back to one without a new user visit. The current
    // visit keeps its key so the prefilled page is reused instead of fetched again.
    syncPage(target: number) {
      setPaging((value) => {
        if (value.scope !== scope || value.page === target) return value;
        return {
          ...value,
          page: target,
          cursorStack: target <= 1 ? [] : value.cursorStack.slice(0, target - 1),
        };
      });
    },
  };
}

/**
 * Advances when the identity or filters change. A scope that is revisited therefore requests the
 * current ranking instead of reusing results cached before the user left it.
 */
function useScopeEpoch(scope: string | null) {
  const [stored, setStored] = useState<{ scope: string | null; epoch: number }>({
    scope,
    epoch: 0,
  });
  if (stored.scope === scope) return stored.epoch;
  setStored({ scope, epoch: stored.epoch + 1 });
  return stored.epoch + 1;
}

// Keep the grid mounted during a page change, never across filters or sessions.
function retainPage(
  scope: string | null,
  epoch: number,
): Pick<UseQueryOptions<CourseSearchResponse>, "meta" | "placeholderData"> {
  return {
    meta: { scope, epoch },
    placeholderData: (data, previous) =>
      scope !== null && previous?.meta?.scope === scope && previous.meta.epoch === epoch
        ? data
        : undefined,
  };
}

function useKeywordResults({
  identity,
  scope,
  epoch,
  searchInstance,
  visit,
  page,
  category,
  keyword,
  tagIds,
  enabled,
  onPageSync,
}: KeywordResultsInput) {
  const queryClient = useQueryClient();
  // The server accepts one version per scope. A first search has none, so it sends no header.
  const versions = useRef(new Map<string, string>());
  // The key of the requested page after a response moved the search to another page. It is
  // removed once the new page is active, so the superseded page cannot be shown from cache.
  const discardedKey = useRef<readonly unknown[] | null>(null);
  const queryKey = courseSearchKey(identity, scope, epoch, searchInstance, visit, page);
  const requestedVersion = scope === null ? undefined : versions.current.get(scope);

  // Every mount and page visit gets its own key, so every keyword page and every return to an
  // earlier page requests the current ranking with the original filters.
  const result = useQuery<CourseSearchResponse>({
    queryKey,
    ...retainPage(scope, epoch),
    queryFn: async ({ signal }) => {
      const request = {
        categoryId: category,
        tagIds,
        keyword,
        page,
        size: SEARCH_LIMIT,
      };
      const response = identity
        ? await api.courses.search(request, { signal, indexVersion: requestedVersion })
        : await api.courses.searchPublic(request, { signal, indexVersion: requestedVersion });
      if (typeof response.indexVersion !== "string" || response.indexVersion.length === 0) {
        throw new Error("Course search response is missing indexVersion.");
      }
      return response;
    },
    enabled,
    staleTime: 30_000,
    retry: false,
  });

  useEffect(() => {
    const response = result.data;
    if (!enabled || result.isPlaceholderData || response?.indexVersion === undefined) return;
    if (scope !== null) {
      versions.current.set(scope, response.indexVersion);
    }
    if (response.page === undefined || response.page === page) return;
    // The response page is already the ranking the user should see. Cache it under that page's
    // key and let the next render switch pages without asking the server for it again.
    queryClient.setQueryData(
      courseSearchKey(identity, scope, epoch, searchInstance, visit, response.page),
      response,
    );
    discardedKey.current = queryKey;
    onPageSync(response.page);
  }, [
    enabled,
    result.data,
    result.isPlaceholderData,
    scope,
    page,
    identity,
    epoch,
    searchInstance,
    visit,
    queryClient,
    onPageSync,
    queryKey,
  ]);

  useEffect(() => {
    const discarded = discardedKey.current;
    if (discarded === null) return;
    discardedKey.current = null;
    queryClient.removeQueries({ queryKey: discarded, exact: true });
  }, [page, queryClient]);

  return result;
}

function useDirectoryResults({
  identity,
  scope,
  epoch,
  page,
  cursor,
  category,
  tagIds,
  enabled,
}: DirectoryResultsInput) {
  const queryKey = identity
    ? protectedQueryKey(identity, "course-directory", scope, epoch, page)
    : ["public", "course-directory", scope, epoch, cursor];
  return useQuery<CourseSearchResponse>({
    queryKey,
    ...retainPage(scope, epoch),
    queryFn: async ({ signal }) => {
      if (identity) {
        return api.courses.search(
          {
            categoryId: category,
            tagIds,
            page,
            size: SEARCH_LIMIT,
          },
          { signal },
        );
      }
      const response = await api.courses.searchPublic(
        {
          categoryId: category,
          tagIds,
          cursor,
          limit: SEARCH_LIMIT,
        },
        { signal },
      );
      // Cursor responses carry no page number. Keep it with the displayed items.
      return { ...response, page };
    },
    enabled,
    staleTime: 30_000,
    retry: false,
  });
}

function searchScope(
  identity: Identity | null,
  category: string | undefined,
  keyword: string,
  sortedTagIds: readonly string[],
) {
  return JSON.stringify([
    identity?.accountId ?? null,
    identity?.session.issuedAt ?? null,
    category ?? null,
    keyword,
    sortedTagIds.join(","),
  ]);
}

function courseSearchKey(
  identity: Identity | null,
  scope: string | null,
  epoch: number,
  searchInstance: string,
  visit: number,
  page: number,
) {
  const key = [scope, epoch, searchInstance, visit, page];
  return identity
    ? protectedQueryKey(identity, "course-search", ...key)
    : ["public", "course-search", ...key];
}

function searchSummary(
  keywordSearch: boolean,
  total: number | undefined,
  authenticated: boolean,
  itemCount: number,
) {
  if (keywordSearch) {
    if (total === undefined) return null;
    return `有 ${total} 门相关课程`;
  }
  if (authenticated) {
    if (total === undefined) return null;
    return `共 ${total} 门课程`;
  }
  return `本页 ${itemCount} 门课程`;
}

function lastPageOf(
  directPages: boolean,
  total: number | undefined,
  page: number,
  nextCursor: string | undefined,
) {
  if (directPages) {
    return Math.max(1, Math.ceil((total ?? 0) / SEARCH_LIMIT));
  }
  return page + (nextCursor === undefined ? 0 : 1);
}
