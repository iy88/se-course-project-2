import { useInfiniteQuery, useQuery, type UseQueryResult } from "@tanstack/react-query";
import { useNavigate } from "@tanstack/react-router";
import {
  useEffect,
  useState,
  type Dispatch,
  type FormEvent,
  type ReactNode,
  type SetStateAction,
} from "react";
import { api } from "../api";
import { CourseCard, type CourseCardModel } from "../components/CourseCard";
import { protectedQueryKey } from "../identity";
import { sessionIdentity, useSessionState } from "../session";

const SEARCH_LIMIT = 12;
const TAG_LIMIT = 4;

type Props = { category?: string; keyword: string; tagIds: readonly string[] };

type SearchResponse = {
  items: CourseCardModel[];
  nextCursor?: string;
  total?: number;
  hasNext?: boolean;
  page?: number;
  size?: number;
};

type TagOption = { tagId: string; name?: string };

type Paging = { scope: string | null; page: number; cursorStack: string[] };

export function CoursesPage({ category, keyword, tagIds }: Props) {
  const navigate = useNavigate();
  const session = useSessionState();
  const identity = sessionIdentity(session);
  const sessionReady = session.status === "ready";
  const authenticated = identity !== null;
  const [term, setTerm] = useState(keyword);
  const categories = useQuery({
    queryKey: ["course-categories"],
    queryFn: () => api.courses.categories(),
    staleTime: 60_000,
  });
  const tagKey = tagIds.join(",");
  // Paging belongs to one identity and one set of filters, and follows a change of either at once.
  const scope = sessionReady
    ? JSON.stringify([identity?.accountId, identity?.session.issuedAt, category, keyword, tagKey])
    : null;
  const { page, setPage, cursorStack, setCursorStack } = usePaging(scope);
  const cursor = cursorStack.at(-1);

  useEffect(() => {
    setTerm(keyword);
  }, [keyword]);

  const results = useQuery<SearchResponse>({
    queryKey: identity
      ? protectedQueryKey(identity, "course-search", category, keyword, tagIds, page)
      : ["public", "course-search", category, keyword, tagIds, cursor],
    enabled: sessionReady,
    queryFn: async () =>
      authenticated
        ? api.courses.search({ categoryId: category, tagIds, keyword, page, size: SEARCH_LIMIT })
        : api.courses.searchPublic({
            categoryId: category,
            tagIds,
            keyword,
            cursor,
            limit: SEARCH_LIMIT,
          }),
  });

  const selectedCategory = categories.data?.items.find((item) => item.categoryId === category);
  const items = sessionReady ? (results.data?.items ?? []) : [];
  function updateSearch(next: { category?: string; keyword?: string; tagIds?: readonly string[] }) {
    const selectedTags = next.tagIds ?? tagIds;
    void navigate({
      to: "/courses",
      search: {
        category: "category" in next ? next.category : category,
        keyword: "keyword" in next ? next.keyword : keyword,
        tagIds: selectedTags.length ? [...selectedTags] : undefined,
      },
    });
  }

  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    updateSearch({ keyword: term.trim() || undefined });
  }

  const hasNext = authenticated
    ? Boolean(results.data?.hasNext)
    : Boolean(results.data?.nextCursor);

  return (
    <section className="page course-search-page">
      <SearchHeading name={selectedCategory?.name} keyword={keyword} />
      <SearchControls
        term={term}
        onTermChange={setTerm}
        onSubmit={submit}
        category={category}
        categories={categories.data?.items}
        onCategoryChange={(category) => updateSearch({ category })}
        tagFilters={
          <TagFilters
            category={category}
            tagIds={tagIds}
            onToggleTag={(tagId) => updateSearch({ tagIds: toggleTag(tagIds, tagId) })}
          />
        }
      />
      <SearchResults
        sessionStatus={session.status}
        results={results}
        items={items}
        authenticated={authenticated}
        pagination={
          <SearchPagination
            authenticated={authenticated}
            page={page}
            cursorStack={cursorStack}
            nextCursor={results.data?.nextCursor}
            hasNext={hasNext}
            setPage={setPage}
            setCursorStack={setCursorStack}
          />
        }
      />
    </section>
  );
}

/**
 * Page and cursor stack of the search. A new scope starts at its first page in the same render
 * that sees the scope, so no request leaves with the position of the scope the user just left.
 * While the identity is unknown the previous position is kept but not used.
 */
function usePaging(scope: string | null) {
  const first = { scope, page: 1, cursorStack: [] };
  const [paging, setPaging] = useState<Paging>(first);
  if (scope !== null && paging.scope !== scope) {
    setPaging(first);
  }
  const current = paging.scope === scope ? paging : first;
  return {
    page: current.page,
    cursorStack: current.cursorStack,
    setPage(update: SetStateAction<number>) {
      setPaging((previous) => ({
        ...previous,
        page: typeof update === "function" ? update(previous.page) : update,
      }));
    },
    setCursorStack(update: SetStateAction<string[]>) {
      setPaging((previous) => ({
        ...previous,
        cursorStack: typeof update === "function" ? update(previous.cursorStack) : update,
      }));
    },
  };
}

function SearchHeading({ name, keyword }: { name?: string; keyword: string }) {
  return (
    <header className="page-head">
      <p className="feature-kicker">课程探索</p>
      <h1>{name ?? "课程目录"}</h1>
      <p className="lead">
        {keyword ? `“${keyword}”的搜索结果` : "按学科浏览公开课程，登录后可检索节正文和关联资料。"}
      </p>
    </header>
  );
}

function toggleTag(tagIds: readonly string[], tagId: string) {
  return tagIds.includes(tagId) ? tagIds.filter((value) => value !== tagId) : [...tagIds, tagId];
}

function TagFilters({
  category,
  tagIds,
  onToggleTag,
}: {
  category?: string;
  tagIds: readonly string[];
  onToggleTag: (tagId: string) => void;
}) {
  const [tagNames, setTagNames] = useState<Record<string, string>>({});
  const tags = useInfiniteQuery({
    queryKey: ["course-tags", category],
    queryFn: ({ pageParam }) =>
      api.courses.tags({ categoryId: category, cursor: pageParam, limit: TAG_LIMIT }),
    initialPageParam: undefined as string | undefined,
    getNextPageParam: (lastPage) => lastPage.nextCursor,
    staleTime: 60_000,
  });
  const tagPages = tags.data?.pages;
  useEffect(() => {
    const items = tagPages?.flatMap((tagPage) => tagPage.items) ?? [];
    if (items.length === 0) return;
    setTagNames((previous) => {
      let changed = false;
      const next = { ...previous };
      for (const item of items) {
        if (next[item.tagId] !== item.name) {
          next[item.tagId] = item.name;
          changed = true;
        }
      }
      return changed ? next : previous;
    });
  }, [tagPages]);

  const loadedTagNames = new Map<string, string>();
  for (const tagPage of tagPages ?? []) {
    for (const tag of tagPage.items) loadedTagNames.set(tag.tagId, tag.name);
  }
  const selectedTags: TagOption[] = tagIds.map((tagId) => ({
    tagId,
    name: loadedTagNames.get(tagId) ?? tagNames[tagId],
  }));
  const tagOptions: TagOption[] = [];
  for (const [tagId, name] of loadedTagNames) {
    if (!tagIds.includes(tagId)) tagOptions.push({ tagId, name });
  }

  return (
    <TagOptions
      selectedTags={selectedTags}
      tagOptions={tagOptions}
      tagPending={tags.isPending}
      tagError={tags.isError && !tags.isFetchNextPageError}
      tagFetchingMore={tags.isFetchingNextPage}
      tagMoreError={tags.isFetchNextPageError}
      tagHasMore={Boolean(tags.hasNextPage)}
      onLoadMoreTags={() => void tags.fetchNextPage()}
      onRetryTags={() => void tags.refetch()}
      onToggleTag={onToggleTag}
    />
  );
}

function TagOptions({
  selectedTags,
  tagOptions,
  tagPending,
  tagError,
  tagFetchingMore,
  tagMoreError,
  tagHasMore,
  onLoadMoreTags,
  onRetryTags,
  onToggleTag,
}: {
  selectedTags: TagOption[];
  tagOptions: TagOption[];
  tagPending: boolean;
  tagError: boolean;
  tagFetchingMore: boolean;
  tagMoreError: boolean;
  tagHasMore: boolean;
  onLoadMoreTags: () => void;
  onRetryTags: () => void;
  onToggleTag: (tagId: string) => void;
}) {
  return (
    <>
      <SelectedTags tags={selectedTags} onToggleTag={onToggleTag} />
      <div className="filter-block">
        <span className="filter-label">主题标签</span>
        <div className="filter-options">
          {tagPending ? (
            <p className="filter-status" aria-busy="true">
              正在加载标签…
            </p>
          ) : null}
          {tagError ? (
            <div className="filter-status" role="alert">
              <span>暂时无法加载标签。</span>
              <button
                type="button"
                className="button button-secondary button-sm"
                onClick={onRetryTags}
              >
                重试
              </button>
            </div>
          ) : null}
          {!tagPending && !tagError && tagOptions.length === 0 ? (
            <p className="filter-status">暂无可用标签。</p>
          ) : null}
          {tagOptions.length > 0 ? (
            <div className="filter-chips">
              {tagOptions.map((tag) => (
                <button
                  type="button"
                  key={tag.tagId}
                  className="filter-chip"
                  onClick={() => onToggleTag(tag.tagId)}
                >
                  {tag.name}
                </button>
              ))}
            </div>
          ) : null}
          {tagFetchingMore ? (
            <p className="filter-status" aria-busy="true">
              正在加载更多标签…
            </p>
          ) : null}
          {tagMoreError ? (
            <div className="filter-status" role="alert">
              <span>暂时无法加载更多标签。</span>
              <button
                type="button"
                className="button button-secondary button-sm"
                onClick={onLoadMoreTags}
              >
                重试
              </button>
            </div>
          ) : null}
          {tagHasMore && !tagError && !tagMoreError ? (
            <button
              type="button"
              className="button button-secondary button-sm filter-more"
              disabled={tagFetchingMore}
              onClick={onLoadMoreTags}
            >
              加载更多标签
            </button>
          ) : null}
        </div>
      </div>
    </>
  );
}

function SelectedTags({
  tags,
  onToggleTag,
}: {
  tags: TagOption[];
  onToggleTag: (tagId: string) => void;
}) {
  return tags.length > 0 ? (
    <div className="filter-block">
      <span className="filter-label">已选条件</span>
      <div className="filter-chips">
        {tags.map((tag) => (
          <button
            type="button"
            key={tag.tagId}
            className="filter-chip filter-chip-selected"
            aria-pressed="true"
            onClick={() => onToggleTag(tag.tagId)}
          >
            {tag.name ?? "已选标签"}
          </button>
        ))}
      </div>
    </div>
  ) : null;
}

function SearchControls({
  term,
  onTermChange,
  onSubmit,
  category,
  categories,
  onCategoryChange,
  tagFilters,
}: {
  term: string;
  onTermChange: (value: string) => void;
  onSubmit: (event: FormEvent<HTMLFormElement>) => void;
  category?: string;
  categories?: readonly { categoryId: string; name: string }[];
  onCategoryChange: (category?: string) => void;
  tagFilters: ReactNode;
}) {
  return (
    <div className="search-panel">
      <form className="course-search-form" role="search" onSubmit={onSubmit}>
        <label htmlFor="course-search-input">搜索课程</label>
        <div className="course-search-row">
          <input
            id="course-search-input"
            value={term}
            onChange={(event) => onTermChange(event.target.value)}
            placeholder="输入课程名、简介或章节关键词"
            autoComplete="off"
          />
          <button type="submit" className="button">
            搜索
          </button>
        </div>
      </form>

      <div className="filter-block">
        <span className="filter-label">分类</span>
        <div className="filter-chips">
          <button
            type="button"
            className={category ? "filter-chip" : "filter-chip filter-chip-selected"}
            onClick={() => onCategoryChange(undefined)}
          >
            全部
          </button>
          {categories?.map((item) => (
            <button
              type="button"
              key={item.categoryId}
              className={
                category === item.categoryId ? "filter-chip filter-chip-selected" : "filter-chip"
              }
              onClick={() => onCategoryChange(item.categoryId)}
            >
              {item.name}
            </button>
          ))}
        </div>
      </div>

      {tagFilters}
    </div>
  );
}

function SearchResults({
  sessionStatus,
  results,
  items,
  authenticated,
  pagination,
}: {
  sessionStatus: ReturnType<typeof useSessionState>["status"];
  results: UseQueryResult<SearchResponse>;
  items: CourseCardModel[];
  authenticated: boolean;
  pagination: ReactNode;
}) {
  if (sessionStatus !== "ready" && sessionStatus !== "checking") return null;
  const pending = sessionStatus === "checking" || results.isPending;
  if (pending) {
    return (
      <p className="search-status" aria-busy="true">
        {sessionStatus === "checking" ? "正在确认登录状态…" : "正在搜索课程…"}
      </p>
    );
  }
  if (results.isError) {
    return (
      <div className="section-empty" role="alert">
        <p>暂时无法加载课程，请稍后重试。</p>
        <button
          type="button"
          className="button button-secondary button-sm"
          onClick={() => results.refetch()}
        >
          重试
        </button>
      </div>
    );
  }
  if (items.length === 0) {
    return <p className="section-empty">没有找到符合条件的课程。</p>;
  }

  const total = authenticated ? results.data?.total : undefined;
  return (
    <>
      <div className="search-summary">
        <span>
          {total == null ? "本页" : "共"} {total ?? items.length} 门课程
          {authenticated ? "" : "（公开结果）"}
        </span>
      </div>
      <ul className="course-grid">
        {items.map((course) => (
          <CourseCard course={course} key={course.courseId} />
        ))}
      </ul>
      {pagination}
    </>
  );
}

function SearchPagination({
  authenticated,
  page,
  cursorStack,
  nextCursor,
  hasNext,
  setPage,
  setCursorStack,
}: {
  authenticated: boolean;
  page: number;
  cursorStack: string[];
  nextCursor?: string;
  hasNext: boolean;
  setPage: Dispatch<SetStateAction<number>>;
  setCursorStack: Dispatch<SetStateAction<string[]>>;
}) {
  return (
    <div className="search-pagination">
      {authenticated ? (
        <>
          <button
            type="button"
            className="button button-secondary button-sm"
            disabled={page <= 1}
            onClick={() => setPage((value) => Math.max(1, value - 1))}
          >
            上一页
          </button>
          <span>第 {page} 页</span>
          <button
            type="button"
            className="button button-secondary button-sm"
            disabled={!hasNext}
            onClick={() => setPage((value) => value + 1)}
          >
            下一页
          </button>
        </>
      ) : (
        <>
          <button
            type="button"
            className="button button-secondary button-sm"
            disabled={cursorStack.length === 0}
            onClick={() => setCursorStack((stack) => stack.slice(0, -1))}
          >
            上一页
          </button>
          <button
            type="button"
            className="button button-secondary button-sm"
            disabled={!hasNext}
            onClick={() => {
              if (nextCursor) {
                setCursorStack((stack) => [...stack, nextCursor]);
              }
            }}
          >
            下一页
          </button>
        </>
      )}
    </div>
  );
}
