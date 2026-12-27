import { useInfiniteQuery } from "@tanstack/react-query";
import type { components } from "@project2/api-client";
import { api } from "../../api";
import { protectedQueryKey, type Identity } from "../../identity";
import type { Summary, Mistake } from "../practice/api";

export type FavoriteCourse = components["schemas"]["FavoriteCourse"];
export type LibraryProps = { identity: Identity; compact?: boolean };
type Page<T> = { items: T[]; page: number; size: number; total: number };
function usePersonalList<T>(
  { identity, compact }: LibraryProps,
  kind: "history" | "favorites" | "mistakes",
  path: string,
  query?: object,
) {
  const size = compact ? 3 : 12;
  const list = useInfiniteQuery({
    queryKey: protectedQueryKey(identity, "library", kind, path, size),
    queryFn: ({ pageParam, signal }) =>
      api.request<Page<T>>(path, { signal, query: { ...query, page: pageParam, size } }),
    initialPageParam: 1,
    getNextPageParam: (last) => (last.page * last.size < last.total ? last.page + 1 : undefined),
    retry: false,
  });
  return { ...list, items: list.data?.pages.flatMap((page) => page.items) ?? [] };
}
export function useRecords(props: LibraryProps, favorites: boolean) {
  return usePersonalList<Summary>(props, favorites ? "favorites" : "history", "/me/practices", {
    favorites,
  });
}
export function useSavedCourses(props: LibraryProps) {
  return usePersonalList<FavoriteCourse>(props, "favorites", "/me/favorite-courses");
}
export function useMistakes(props: LibraryProps) {
  return usePersonalList<Mistake>(props, "mistakes", "/me/mistakes");
}
export function groups<T>(items: T[], key: (item: T) => string) {
  const byKey = new Map<string, T[]>();
  for (const item of items) {
    const id = key(item);
    const group = byKey.get(id);
    if (group) group.push(item);
    else byKey.set(id, [item]);
  }
  return [...byKey];
}
