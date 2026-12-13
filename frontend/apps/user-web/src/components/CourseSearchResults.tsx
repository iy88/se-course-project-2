import { ApiError } from "@project2/api-client";
import type { UseQueryResult } from "@tanstack/react-query";
import type { CourseSearchResponse } from "../hooks/use-course-search";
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
  onRestart,
}: {
  sessionStatus: SessionState["status"];
  results: UseQueryResult<CourseSearchResponse>;
  items: CourseCardModel[];
  summary: string | null;
  page: number;
  lastPage: number;
  onSelect: (page: number) => void;
  onRestart: () => void;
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
    return <SearchError error={results.error} onRestart={onRestart} onRetry={results.refetch} />;
  }
  if (items.length === 0) {
    return <p className="section-empty">没有找到符合条件的课程。</p>;
  }

  return (
    <>
      {summary ? (
        <div className="search-summary">
          <span>{summary}</span>
        </div>
      ) : null}
      <ul className="course-grid">
        {items.map((course) => (
          <CourseCard course={course} key={course.courseId} />
        ))}
      </ul>
      <SearchPagination page={page} lastPage={lastPage} onSelect={onSelect} />
    </>
  );
}

function SearchError({
  error,
  onRestart,
  onRetry,
}: {
  error: Error;
  onRestart: () => void;
  onRetry: () => void;
}) {
  const expired =
    error instanceof ApiError && (error.status === 410 || error.code === "SEARCH_SNAPSHOT_EXPIRED");
  if (expired) {
    return (
      <div className="section-empty" role="alert">
        <p>搜索结果已失效，请重新搜索</p>
        <button type="button" className="button button-secondary button-sm" onClick={onRestart}>
          重新搜索
        </button>
      </div>
    );
  }
  return (
    <div className="section-empty" role="alert">
      <p>暂时无法加载课程，请稍后重试。</p>
      <button type="button" className="button button-secondary button-sm" onClick={onRetry}>
        重试
      </button>
    </div>
  );
}

function SearchPagination({
  page,
  lastPage,
  onSelect,
}: {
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
        disabled={page <= 1}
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
        disabled={page >= lastPage}
        onClick={() => onSelect(page + 1)}
      >
        <svg aria-hidden="true" viewBox="0 0 20 20">
          <path d="m7.5 4.5 5.5 5.5-5.5 5.5" />
        </svg>
      </button>
    </nav>
  );
}
