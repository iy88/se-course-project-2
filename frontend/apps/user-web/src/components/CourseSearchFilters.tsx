import { useInfiniteQuery } from "@tanstack/react-query";
import { useEffect, useState, type FormEvent } from "react";
import { api } from "../api";

const TAG_LIMIT = 4;

type TagOption = { tagId: string; name?: string };

export function SearchHeading({ name, keyword }: { name?: string; keyword: string }) {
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

export function toggleTag(tagIds: readonly string[], tagId: string) {
  return tagIds.includes(tagId) ? tagIds.filter((value) => value !== tagId) : [...tagIds, tagId];
}

export function CourseSearchControls({
  term,
  onTermChange,
  onSubmit,
  category,
  categories,
  onCategoryChange,
  tagIds,
  onToggleTag,
}: {
  term: string;
  onTermChange: (value: string) => void;
  onSubmit: (event: FormEvent<HTMLFormElement>) => void;
  category?: string;
  categories?: readonly { categoryId: string; name: string }[];
  onCategoryChange: (category?: string) => void;
  tagIds: readonly string[];
  onToggleTag: (tagId: string) => void;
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

      <TagFilters category={category} tagIds={tagIds} onToggleTag={onToggleTag} />
    </div>
  );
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

function TagOptions(props: {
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
  const empty = !props.tagPending && !props.tagError && props.tagOptions.length === 0;
  const showMore = props.tagHasMore && !props.tagError && !props.tagMoreError;
  return (
    <>
      <SelectedTags tags={props.selectedTags} onToggleTag={props.onToggleTag} />
      <div className="filter-block">
        <span className="filter-label">主题标签</span>
        <div className="filter-options">
          <TagLoadState
            pending={props.tagPending}
            error={props.tagError}
            empty={empty}
            onRetry={props.onRetryTags}
          />
          <TagChips tags={props.tagOptions} onToggleTag={props.onToggleTag} />
          <TagMoreState
            fetchingMore={props.tagFetchingMore}
            moreError={props.tagMoreError}
            showMore={showMore}
            onLoadMore={props.onLoadMoreTags}
          />
        </div>
      </div>
    </>
  );
}

function TagLoadState({
  pending,
  error,
  empty,
  onRetry,
}: {
  pending: boolean;
  error: boolean;
  empty: boolean;
  onRetry: () => void;
}) {
  return (
    <>
      {pending ? (
        <p className="filter-status" aria-busy="true">
          正在加载标签…
        </p>
      ) : null}
      {error ? (
        <div className="filter-status" role="alert">
          <span>暂时无法加载标签。</span>
          <button type="button" className="button button-secondary button-sm" onClick={onRetry}>
            重试
          </button>
        </div>
      ) : null}
      {empty ? <p className="filter-status">暂无可用标签。</p> : null}
    </>
  );
}

function TagChips({
  tags,
  onToggleTag,
}: {
  tags: TagOption[];
  onToggleTag: (tagId: string) => void;
}) {
  if (tags.length === 0) return null;
  return (
    <div className="filter-chips">
      {tags.map((tag) => (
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
  );
}

function TagMoreState({
  fetchingMore,
  moreError,
  showMore,
  onLoadMore,
}: {
  fetchingMore: boolean;
  moreError: boolean;
  showMore: boolean;
  onLoadMore: () => void;
}) {
  return (
    <>
      {fetchingMore ? (
        <p className="filter-status" aria-busy="true">
          正在加载更多标签…
        </p>
      ) : null}
      {moreError ? (
        <div className="filter-status" role="alert">
          <span>暂时无法加载更多标签。</span>
          <button type="button" className="button button-secondary button-sm" onClick={onLoadMore}>
            重试
          </button>
        </div>
      ) : null}
      {showMore ? (
        <button
          type="button"
          className="button button-secondary button-sm filter-more"
          disabled={fetchingMore}
          onClick={onLoadMore}
        >
          加载更多标签
        </button>
      ) : null}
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
