import { useInfiniteQuery } from "@tanstack/react-query";
import { protectedQueryKey, type Identity } from "../../identity";
import { api } from "../../api";
import { flattenHistory } from "./history-utils";
import type { QaSessionPage } from "./types";

const historyPageSize = 20;

function selectHistory(data: { pages: QaSessionPage[] }) {
  return flattenHistory(data.pages);
}

export function useQaHistory(identity: Identity | null) {
  return useInfiniteQuery({
    queryKey: identity
      ? protectedQueryKey(identity, "qa", "history")
      : (["protected", "anonymous", "qa", "history"] as const),
    queryFn: ({ pageParam }) => api.qa.listSessions({ page: pageParam, size: historyPageSize }),
    initialPageParam: 1,
    select: selectHistory,
    getNextPageParam: (last) => (last.page * last.size < last.total ? last.page + 1 : undefined),
    enabled: identity !== null,
    retry: false,
  });
}
