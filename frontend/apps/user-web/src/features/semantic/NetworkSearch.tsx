import { useInfiniteQuery } from "@tanstack/react-query";
import { useEffect, useState } from "react";
import { protectedQueryKey, type Identity } from "../../identity";
import { findNodes, type SemanticNode, type SemanticNodePage } from "./api";

export function NetworkSearch({
  identity,
  nodes,
  onResult,
}: {
  identity: Identity;
  nodes: SemanticNode[];
  onResult: (node: SemanticNode) => void;
}) {
  const [term, setTerm] = useState("");
  const [debounced, setDebounced] = useState("");
  const [open, setOpen] = useState(false);
  const keyword = term.trim();

  useEffect(() => {
    const timer = window.setTimeout(() => setDebounced(keyword), 220);
    return () => window.clearTimeout(timer);
  }, [keyword]);

  const current = debounced === keyword;
  const search = useInfiniteQuery({
    queryKey: protectedQueryKey(identity, "network-title-search", debounced),
    enabled: open && debounced.length > 0 && current,
    queryFn: ({ pageParam, signal }) => findNodes(debounced, pageParam, signal),
    initialPageParam: null as string | null,
    getNextPageParam: (page) => page.nextCursor ?? undefined,
    staleTime: 0,
    retry: false,
  });

  const results = search.isError
    ? []
    : searchResults(nodes, keyword, current ? search.data?.pages : undefined);
  const shown = open && Boolean(keyword);
  return (
    <div
      className="semantic-search"
      onKeyDown={(event) => {
        if (event.key === "Escape") setOpen(false);
      }}
      onBlur={(event) => {
        if (!event.currentTarget.contains(event.relatedTarget)) setOpen(false);
      }}
    >
      <label className="semantic-search-field">
        <span className="semantic-sr-only">搜索课程或章节</span>
        <svg
          aria-hidden="true"
          width="18"
          height="18"
          viewBox="0 0 24 24"
          fill="none"
          stroke="currentColor"
          strokeWidth="1.8"
        >
          <circle cx="10.8" cy="10.8" r="6.6" />
          <path d="m16 16 4 4" />
        </svg>
        <input
          type="search"
          placeholder="搜索课程或章节"
          maxLength={120}
          value={term}
          aria-controls={shown ? "semantic-search-results" : undefined}
          onFocus={() => setOpen(true)}
          onChange={(event) => {
            setTerm(event.currentTarget.value);
            setOpen(true);
          }}
        />
      </label>
      {shown ? (
        <SearchResults
          results={results}
          loading={!current || search.isPending}
          error={search.isError}
          hasNext={current && search.hasNextPage}
          fetchingNext={search.isFetchingNextPage}
          onNext={() => void search.fetchNextPage()}
          onRetry={() => void search.refetch()}
          onPick={(node) => {
            setOpen(false);
            setTerm("");
            onResult(node);
          }}
        />
      ) : null}
    </div>
  );
}

function searchResults(nodes: SemanticNode[], keyword: string, pages: SemanticNodePage[] = []) {
  const normalized = keyword.toLocaleLowerCase();
  const results = new Map<string, SemanticNode>();
  for (const node of nodes) {
    if (node.title.toLocaleLowerCase().includes(normalized)) results.set(node.nodeKey, node);
  }
  for (const page of pages) {
    for (const node of page.items) results.set(node.nodeKey, node);
  }
  return [...results.values()];
}

type ResultsProps = {
  results: SemanticNode[];
  loading: boolean;
  error: boolean;
  hasNext: boolean;
  fetchingNext: boolean;
  onPick: (node: SemanticNode) => void;
  onNext: () => void;
  onRetry: () => void;
};

function SearchResults({
  results,
  loading,
  error,
  hasNext,
  fetchingNext,
  onPick,
  onNext,
  onRetry,
}: ResultsProps) {
  return (
    <section
      id="semantic-search-results"
      className="semantic-search-results"
      aria-label="标题搜索结果"
    >
      {error ? (
        <div className="semantic-search-state" role="alert">
          暂时无法搜索。
          <button type="button" onClick={onRetry}>
            重试搜索
          </button>
        </div>
      ) : null}
      {loading ? (
        <p className="semantic-search-state" role="status">
          正在搜索…
        </p>
      ) : null}
      {!loading && !error && !results.length ? (
        <p className="semantic-search-state" role="status">
          未找到匹配标题。
        </p>
      ) : null}
      {results.length ? (
        <ul>
          {results.map((node) => (
            <li key={node.nodeKey}>
              <button type="button" onClick={() => onPick(node)}>
                <strong>{node.title}</strong>
                <small>
                  {node.nodeType === "COURSE"
                    ? "课程"
                    : [node.courseTitle, node.chapterTitle].filter(Boolean).join(" / ")}
                </small>
              </button>
            </li>
          ))}
        </ul>
      ) : null}
      {!error && hasNext ? (
        <button
          type="button"
          className="semantic-search-more"
          disabled={fetchingNext}
          onClick={onNext}
        >
          更多标题
        </button>
      ) : null}
    </section>
  );
}
