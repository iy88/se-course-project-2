import { ApiError } from "@project2/api-client";
import { NavigationIcon } from "@project2/ui/shell";
import { Link } from "@tanstack/react-router";
import { useCallback, useEffect, useMemo, useRef } from "react";
import {
  browsePeriodLabels,
  browseItemKey,
  formatBrowseDate,
  groupBrowsePeriods,
  mergeBrowsePages,
  type BrowsePeriodGroup,
} from "../learning/browsing";
import type { Identity } from "../identity";
import { useRecentBrowsing } from "../hooks/use-recent-learning";
import { sessionIdentity, useSessionState } from "../session";
import { BrowseItemCard } from "../components/RecentBrowsingItems";
import "../learning/browsing.css";

const PAGE_LIMIT = 10;
const LOAD_ERROR_MESSAGE = "加载更多记录失败。";

function initialErrorMessage(error: unknown) {
  return error instanceof ApiError && error.status === 403
    ? "当前账号无权查看学习记录。"
    : "最近浏览暂不可用，请重试。";
}

function useBrowseLoadMore(browsing: ReturnType<typeof useRecentBrowsing>) {
  const { fetchNextPage, hasNextPage, isFetching, isFetchNextPageError } = browsing;
  const sentinelRef = useRef<HTMLDivElement | null>(null);
  const loadMore = useCallback(() => {
    if (hasNextPage && !isFetching) {
      void fetchNextPage({ cancelRefetch: false });
    }
  }, [fetchNextPage, hasNextPage, isFetching]);

  useEffect(() => {
    const sentinel = sentinelRef.current;
    if (
      !sentinel ||
      !hasNextPage ||
      isFetching ||
      isFetchNextPageError ||
      typeof IntersectionObserver === "undefined"
    ) {
      return;
    }
    const observer = new IntersectionObserver(
      (entries) => {
        if (entries.some((entry) => entry.isIntersecting)) loadMore();
      },
      { rootMargin: "240px 0px" },
    );
    observer.observe(sentinel);
    return () => observer.disconnect();
  }, [hasNextPage, isFetching, isFetchNextPageError, browsing.data?.pages.length, loadMore]);

  return { sentinelRef, loadMore };
}

function RecentBrowsingTimeline({ identity }: { identity: Identity }) {
  const browsing = useRecentBrowsing(identity, PAGE_LIMIT);
  const pages = browsing.data?.pages;
  const groups = useMemo(() => groupBrowsePeriods(mergeBrowsePages(pages ?? [])), [pages]);
  const { sentinelRef, loadMore } = useBrowseLoadMore(browsing);

  if (browsing.isPending) {
    return (
      <p className="muted" role="status">
        正在读取最近浏览…
      </p>
    );
  }
  if (browsing.isError && !browsing.data) {
    return (
      <div className="learning-records-error" role="alert">
        <p>{initialErrorMessage(browsing.error)}</p>
        <button type="button" className="button secondary" onClick={() => void browsing.refetch()}>
          重试最近浏览
        </button>
      </div>
    );
  }
  if (groups.length === 0 && !browsing.hasNextPage && !browsing.isFetchingNextPage) {
    return <p className="muted">暂无最近浏览记录。</p>;
  }

  return (
    <div className="browse-timeline" aria-busy={browsing.isFetchingNextPage}>
      {groups.map((group) => (
        <BrowsePeriodSection key={group.period} group={group} />
      ))}
      {browsing.hasNextPage ? (
        <div className="browse-load-area">
          <div ref={sentinelRef} className="browse-scroll-anchor" aria-hidden="true" />
          {browsing.isFetchNextPageError ? (
            <div className="browse-load-error" role="alert">
              <p>{LOAD_ERROR_MESSAGE}</p>
              <button type="button" className="button secondary" onClick={loadMore}>
                重试加载更多
              </button>
            </div>
          ) : (
            <button
              type="button"
              className="button secondary"
              onClick={loadMore}
              disabled={browsing.isFetching}
            >
              {browsing.isFetchingNextPage ? "正在加载更多…" : "加载更多记录"}
            </button>
          )}
        </div>
      ) : null}
    </div>
  );
}

function BrowsePeriodSection({ group }: { group: BrowsePeriodGroup }) {
  return (
    <section className="browse-period" aria-labelledby={`browse-period-${group.period}`}>
      <div className="browse-period-rail">
        <div className="browse-period-node">
          <span className="browse-period-dot" aria-hidden="true" />
          <h2 id={`browse-period-${group.period}`} className="browse-period-label">
            {browsePeriodLabels[group.period]}
          </h2>
        </div>
      </div>
      <div className="browse-period-content">
        {group.days.map((day) => (
          <section key={day.date} className="browse-day" aria-label={formatBrowseDate(day.date)}>
            {group.period === "LAST_WEEK" ? (
              <h3 className="browse-day-heading">{formatBrowseDate(day.date)}</h3>
            ) : null}
            <div className="browse-card-grid">
              {day.items.map((item) => (
                <BrowseItemCard key={browseItemKey(item)} item={item} />
              ))}
            </div>
          </section>
        ))}
      </div>
    </section>
  );
}

export function RecentBrowsingPage() {
  const current = sessionIdentity(useSessionState());
  if (!current) {
    return null;
  }
  return (
    <section className="page recent-browsing-page">
      <header className="browse-page-head">
        <h1>最近浏览</h1>
        <Link
          to="/dashboard"
          className="navigation-icon-link back-link"
          aria-label="返回学习空间"
          title="返回学习空间"
        >
          <NavigationIcon name="back" />
        </Link>
      </header>
      <RecentBrowsingTimeline
        key={`${current.accountId}:${current.session.issuedAt}`}
        identity={current}
      />
    </section>
  );
}
