import { Link } from "@tanstack/react-router";
import { useState, type Dispatch, type SetStateAction } from "react";
import type { FeedbackListItem, FeedbackStage } from "../features/feedback/api";
import { userFeedbackErrorMessage } from "../features/feedback/messages";
import { useFeedbackIdentity, useMyFeedbackList } from "../features/feedback/hooks";
import {
  feedbackHandlerRoleLabel,
  feedbackStageLabel,
  feedbackTypeLabel,
  formatFeedbackDateTime,
  userFeedbackStageLabels,
} from "../features/feedback/labels";

const pageSize = 20;
const stageValues: readonly FeedbackStage[] = ["pending", "in_progress", "replied"];

function FeedbackListFilters({
  stage,
  onStageChange,
  onClear,
}: {
  stage: FeedbackStage | "";
  onStageChange: (stage: FeedbackStage | "") => void;
  onClear: () => void;
}) {
  return (
    <div className="inline-form">
      <label className="field">
        <span>阶段</span>
        <select
          value={stage}
          onChange={(event) => onStageChange(event.target.value as FeedbackStage | "")}
        >
          <option value="">全部</option>
          {stageValues.map((value) => (
            <option key={value} value={value}>
              {userFeedbackStageLabels[value]}
            </option>
          ))}
        </select>
      </label>
      {stage !== "" ? (
        <button type="button" className="button button-secondary" onClick={onClear}>
          清除筛选
        </button>
      ) : null}
    </div>
  );
}

function FeedbackListItems({ items }: { items: readonly FeedbackListItem[] }) {
  return (
    <ul className="course-list" aria-label="我的反馈列表">
      {items.map((item) => (
        <li key={item.feedbackId} className="course-row">
          <div>
            <h3>{item.targetLabel}</h3>
            <p className="muted">
              {feedbackTypeLabel(item.type)} · {feedbackStageLabel(item.stage)} · 更新于{" "}
              {formatFeedbackDateTime(item.updatedAt)}
              {item.handler
                ? ` · 处理人：${item.handler.name}（${feedbackHandlerRoleLabel(item.handler.role)}）`
                : ""}
            </p>
          </div>
          <Link
            to="/feedback/$feedbackId"
            params={{ feedbackId: item.feedbackId }}
            className="button button-secondary button-sm"
          >
            查看详情
          </Link>
        </li>
      ))}
    </ul>
  );
}

function FeedbackListPagination({
  page,
  displayedPage,
  pageCount,
  total,
  setPage,
}: {
  page: number;
  displayedPage: number;
  pageCount: number;
  total: number;
  setPage: Dispatch<SetStateAction<number>>;
}) {
  return (
    <nav className="notification-pagination" aria-label="我的反馈分页">
      <button
        type="button"
        className="button button-secondary button-sm"
        disabled={page <= 1}
        onClick={() => setPage((current) => Math.max(1, current - 1))}
      >
        上一页
      </button>
      <span className="notification-pagination-status">
        第 {displayedPage} / {pageCount} 页，共 {total} 条
      </span>
      <button
        type="button"
        className="button button-secondary button-sm"
        disabled={page >= pageCount}
        onClick={() => setPage((current) => current + 1)}
      >
        下一页
      </button>
    </nav>
  );
}

export function FeedbackListPage() {
  const identity = useFeedbackIdentity();
  const [stage, setStage] = useState<FeedbackStage | "">("");
  const [page, setPage] = useState(1);
  const list = useMyFeedbackList(identity, {
    ...(stage === "" ? {} : { stage }),
    page,
    size: pageSize,
  });
  const pageCount = list.data
    ? Math.max(1, Math.ceil(list.data.total / Math.max(1, list.data.size)))
    : 1;
  const refreshing = list.isFetching && !list.isPending;

  function changeStage(next: FeedbackStage | "") {
    setStage(next);
    setPage(1);
  }

  function clearStage() {
    setStage("");
    setPage(1);
  }

  return (
    <section className="page">
      <header className="page-head">
        <h1>我的反馈</h1>
        <p className="lead">查看本人提交的课程与资料反馈进展、处理结论和异议记录。</p>
      </header>
      <div className="panel">
        <div className="panel-heading">
          <h2>反馈记录</h2>
          <button
            type="button"
            className="button button-secondary button-sm"
            disabled={refreshing}
            onClick={() => void list.refetch()}
          >
            {refreshing ? "正在刷新…" : "刷新"}
          </button>
        </div>
        <FeedbackListFilters stage={stage} onStageChange={changeStage} onClear={clearStage} />
        {list.isPending ? (
          <p className="maintenance-status" role="status">
            正在加载我的反馈…
          </p>
        ) : null}
        {list.isError ? (
          <div className="notice notice-error" role="alert">
            <span>{userFeedbackErrorMessage(list.error, "我的反馈加载失败，请重试。")}</span>
            <button type="button" className="link-button" onClick={() => void list.refetch()}>
              重试
            </button>
          </div>
        ) : null}
        {list.data && list.data.items.length === 0 ? (
          <p className="maintenance-empty">
            {stage === "" ? "暂无反馈。" : "暂无符合条件的反馈。"}
          </p>
        ) : null}
        {list.data && list.data.items.length > 0 ? (
          <>
            <FeedbackListItems items={list.data.items} />
            <FeedbackListPagination
              page={page}
              displayedPage={list.data.page}
              pageCount={pageCount}
              total={list.data.total}
              setPage={setPage}
            />
          </>
        ) : null}
      </div>
    </section>
  );
}
