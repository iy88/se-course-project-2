import { useInfiniteQuery, useQuery } from "@tanstack/react-query";
import { api } from "../../api";
import { protectedQueryKey, type Identity } from "../../identity";
import { qaApi } from "./api";

const historyPageSize = 20;

export function useQaHistory(identity: Identity | null) {
  return useInfiniteQuery({
    queryKey: identity
      ? protectedQueryKey(identity, "qa", "history")
      : (["protected", "anonymous", "qa", "history"] as const),
    queryFn: ({ pageParam }) => qaApi.listSessions({ page: pageParam, size: historyPageSize }),
    initialPageParam: 1,
    getNextPageParam: (last) => (last.page * last.size < last.total ? last.page + 1 : undefined),
    enabled: identity !== null,
    retry: false,
  });
}

export function useQaQuota(identity: Identity | null) {
  const admin = identity?.accessLevel === "ADMIN";
  return {
    admin,
    query: useQuery({
      queryKey: identity
        ? protectedQueryKey(identity, "qa", "quota")
        : (["protected", "anonymous", "qa", "quota"] as const),
      queryFn: () => api.account.llmQuota(),
      enabled: identity !== null && !admin,
      retry: false,
      staleTime: 0,
      gcTime: 0,
    }),
  };
}
