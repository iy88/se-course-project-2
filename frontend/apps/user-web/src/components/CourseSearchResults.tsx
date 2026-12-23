import type { UseQueryResult } from "@tanstack/react-query";
import { Link } from "@tanstack/react-router";
import type { CourseSearchResponse } from "../hooks/use-course-search";
import { courseSearchErrorMessage, isQuotaSearchError } from "../messages";
import type { SessionState } from "../session";
import { CourseCard, type CourseCardModel } from "./CourseCard";

export function CourseSearchResults({
  sessionStatus,
  results,
  items,
  summary,
  page,
  lastPage,
  onSelect,
}: {
  sessionStatus: SessionState["status"];
  results: UseQueryResult<CourseSearchResponse>;
  items: CourseCardModel[];
  summary: string | null;
  page: number;
  lastPage: number;
  onSelect: (page: number) => void;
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
    return <SearchError error={results.error} onRetry={results.refetch} />;
  }
  const notice =
    results.data?.pageResetReason === "INDEX_VERSION_CHANGED" ? (
      <span className="search-reset-notice" role="status">
        搜索结果已更新，已返回第 1 页
      </span>
    ) : null;
  if (items.length === 0) {
    return (
      <>
        {notice}
        <p className="section-empty">没有找到符合条件的课程。</p>
      </>
    );
  }

  return (
    <>
      {summary ? <div className="search-summary">{summary}</div> : null}
      <ul
        className="course-grid"
        aria-busy={results.isPlaceholderData}
        inert={results.isPlaceholderData}
      >
        {items.map((course) => (
          <CourseCard course={course} key={course.courseId} />
        ))}
      </ul>
      {notice}
      <SearchPagination
        page={page}
        lastPage={lastPage}
        busy={results.isPlaceholderData}
        onSelect={onSelect}
      />
    </>
  );
}

function SearchError({ error, onRetry }: { error: unknown; onRetry: () => void }) {
  return (
    <div className="section-empty" role="alert">
      <p>{courseSearchErrorMessage(error)}</p>
      <div className="search-error-actions">
        {isQuotaSearchError(error) ? (
          <Link to="/account" className="link-button">
            查看我的额度
          </Link>
        ) : null}
        <button type="button" className="button button-secondary button-sm" onClick={onRetry}>
          重试
        </button>
      </div>
    </div>
  );
}

function SearchPagination({
  busy,
  page,
  lastPage,
  onSelect,
}: {
  busy: boolean;
  page: number;
  lastPage: number;
  onSelect: (page: number) => void;
}) {
  const start = Math.max(1, page - 2);
  const end = Math.min(lastPage, page + 2);
  return (
    <nav className="search-pagination" aria-label="课程分页">
      <button
        type="button"
        aria-label="上一页"
        disabled={busy || page <= 1}
        onClick={() => onSelect(page - 1)}
      >
        <svg aria-hidden="true" viewBox="0 0 20 20">
          <path d="m12.5 4.5-5.5 5.5 5.5 5.5" />
        </svg>
      </button>
      {Array.from({ length: end - start + 1 }, (_, offset) => {
        const target = start + offset;
        return (
          <button
            type="button"
            key={target}
            disabled={busy}
            aria-label={`第 ${target} 页`}
            aria-current={target === page ? "page" : undefined}
            onClick={() => onSelect(target)}
          >
            {target}
          </button>
        );
      })}
      <button
        type="button"
        aria-label="下一页"
        disabled={busy || page >= lastPage}
        onClick={() => onSelect(page + 1)}
      >
        <svg aria-hidden="true" viewBox="0 0 20 20">
          <path d="m7.5 4.5 5.5 5.5-5.5 5.5" />
        </svg>
      </button>
    </nav>
  );
}
