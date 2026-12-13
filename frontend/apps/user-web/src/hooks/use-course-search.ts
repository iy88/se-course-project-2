import { useIsMutating, useQuery, useQueryClient } from "@tanstack/react-query";
import { normalizeCourseKeyword, normalizeCourseTagIds } from "@project2/api-client";
import { useEffect, useId, useRef, useState } from "react";
import { api } from "../api";
import type { CourseCardModel } from "../components/CourseCard";
import { protectedQueryKey, type Identity } from "../identity";
import { sessionIdentity, useSessionState } from "../session";
import { signOutMutationKey } from "./use-sign-out";

const SEARCH_LIMIT = 12;
// A snapshot is built once and can be paged for its full server-side lifetime.
const SNAPSHOT_TTL_MS = 300_000;

export type CourseSearchResponse = {
  items: CourseCardModel[];
  nextCursor?: string;
  total?: number;
  hasNext?: boolean;
  page?: number;
  size?: number;
  searchId?: string;
};

type CourseSearchInput = {
  category?: string;
  keyword: string;
  tagIds: readonly string[];
};

type Paging = { scope: string | null; page: number; cursorStack: string[]; visit: number };

type SearchState = { scope: string | null; epoch: number; searchId?: string };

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
  searchId?: string;
  enabled: boolean;
  adoptSearchId: (searchId: string) => void;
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
  // Paging and a keyword snapshot belong to one identity and one set of filters, and follow a
  // change of either at once.
  const scope = sessionReady
    ? searchScope(identity, category, normalizedKeyword, sortedTagIds)
    : null;
  const { currentSearch, adoptSearchId, restartSearch } = useSearchState(scope);
  const pagingScope = scope === null ? null : `${scope}\u0000${currentSearch.epoch}`;
  const paging = usePaging(pagingScope);
  const searchInstance = useId();
  const keywordResults = useKeywordResults({
    identity,
    scope,
    epoch: currentSearch.epoch,
    searchInstance,
    visit: paging.visit,
    page: paging.page,
    category,
    keyword: normalizedKeyword,
    tagIds: sortedTagIds,
    searchId: currentSearch.searchId,
    enabled: sessionReady && keywordSearch && !signingOut,
    adoptSearchId,
  });
  const directoryResults = useDirectoryResults({
    identity,
    scope,
    epoch: currentSearch.epoch,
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
  // snapshots publish their reachable range, so any valid page can be requested directly.
  const lastPage = lastPageOf(keywordSearch || identity !== null, total, paging.page, nextCursor);

  return {
    sessionStatus: session.status,
    categories: categories.data?.items,
    selectedCategory,
    results,
    items,
    summary,
    page: paging.page,
    lastPage,
    nextCursor,
    restartSearch,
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
  };
}

function useSearchState(scope: string | null) {
  const [storedSearch, setStoredSearch] = useState<SearchState>({ scope, epoch: 0 });
  const currentSearch =
    storedSearch.scope === scope
      ? storedSearch
      : { scope, epoch: storedSearch.epoch + 1, searchId: undefined };
  if (storedSearch.scope !== scope) {
    setStoredSearch(currentSearch);
  }
  const epoch = currentSearch.epoch;

  function adoptSearchId(searchId: string) {
    setStoredSearch((current) =>
      current.scope === scope && current.epoch === epoch ? { ...current, searchId } : current,
    );
  }

  // Re-searching advances the epoch, which also resets the page before an old id can be used.
  function restartSearch() {
    setStoredSearch((current) =>
      current.scope === scope ? { scope, epoch: current.epoch + 1 } : current,
    );
  }

  return { currentSearch, adoptSearchId, restartSearch };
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
  searchId,
  enabled,
  adoptSearchId,
}: KeywordResultsInput) {
  const queryClient = useQueryClient();
  // A response may arrive after the user left its page; only the mounted page may replace the id.
  const activePage = useRef(page);
  useEffect(() => {
    activePage.current = page;
  }, [page]);
  // Every mount and page visit gets its own key: a page shown earlier is always checked with the
  // server again, while a response for a rotated id stays under the key of the page it belongs to.
  const keywordKey = (id: string | undefined, searchPage = page) =>
    courseSearchKey(identity, scope, epoch, searchInstance, visit, searchPage, id);

  return useQuery<CourseSearchResponse>({
    queryKey: keywordKey(searchId),
    queryFn: async ({ signal }) => {
      const request = {
        categoryId: category,
        tagIds,
        keyword,
        page,
        size: SEARCH_LIMIT,
        ...(searchId === undefined ? {} : { searchId }),
      };
      const response = identity
        ? await api.courses.search(request, { signal })
        : await api.courses.searchPublic(request, { signal });
      // A live id can be replaced when the index revision changes. The response is already the
      // requested page of the new ranking, so cache it under the returned id before switching;
      // the next page or revisit then follows the new id without requesting this page twice.
      const nextSearchId = response.searchId;
      if (nextSearchId !== undefined && nextSearchId !== searchId && activePage.current === page) {
        queryClient.setQueryData(keywordKey(nextSearchId, page), response);
        adoptSearchId(nextSearchId);
      }
      return response;
    },
    enabled,
    staleTime: SNAPSHOT_TTL_MS,
    retry: false,
  });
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
      return api.courses.searchPublic(
        {
          categoryId: category,
          tagIds,
          cursor,
          limit: SEARCH_LIMIT,
        },
        { signal },
      );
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
  searchId: string | undefined,
) {
  const key = [scope, epoch, searchInstance, visit, page, searchId ?? "new"];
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
    return `可翻 ${total} 门课程${authenticated ? "" : "（公开结果）"}`;
  }
  if (authenticated) {
    if (total === undefined) return null;
    return `共 ${total} 门课程`;
  }
  return `本页 ${itemCount} 门课程（公开结果）`;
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
