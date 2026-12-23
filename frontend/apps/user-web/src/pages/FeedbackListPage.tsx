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
const stageOptions: readonly { value: FeedbackStage | ""; label: string }[] = [
  { value: "", label: "全部" },
  ...stageValues.map((value) => ({ value, label: userFeedbackStageLabels[value] })),
];

function FeedbackStageTabs({
  stage,
  onStageChange,
}: {
  stage: FeedbackStage | "";
  onStageChange: (stage: FeedbackStage | "") => void;
}) {
  return (
    <div className="tab-bar" role="tablist" aria-label="反馈阶段">
      {stageOptions.map((option) => (
        <button
          key={option.value}
          type="button"
          role="tab"
          aria-selected={stage === option.value}
          className={stage === option.value ? "tab-button is-active" : "tab-button"}
          onClick={() => onStageChange(option.value)}
        >
          {option.label}
        </button>
      ))}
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

export function FeedbackListPagination({
  label = "我的反馈分页",
  page,
  displayedPage,
  pageCount,
  total,
  setPage,
}: {
  page: number;
  label?: string;
  displayedPage: number;
  pageCount: number;
  total: number;
  setPage: Dispatch<SetStateAction<number>>;
}) {
  return (
    <nav className="notification-pagination" aria-label={label}>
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

  return (
    <section className="page">
      <header className="page-head">
        <h1>我的反馈</h1>
        <p className="lead">查看本人提交的课程、资料与问答反馈进展、处理结论和异议记录。</p>
      </header>
      <div className="panel">
        <div className="panel-heading">
          <h2>反馈记录</h2>
          <button
            type="button"
            className="button button-secondary icon-button"
            aria-label="刷新"
            title="刷新"
            disabled={refreshing}
            onClick={() => void list.refetch()}
          >
            <svg
              viewBox="0 0 24 24"
              fill="none"
              stroke="currentColor"
              strokeWidth="2"
              strokeLinecap="round"
              strokeLinejoin="round"
              aria-hidden="true"
            >
              <path d="M20 11a8.1 8.1 0 0 0-15.5-3M4 4v4h4M4 13a8.1 8.1 0 0 0 15.5 3M20 20v-4h-4" />
            </svg>
          </button>
        </div>
        <FeedbackStageTabs stage={stage} onStageChange={changeStage} />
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
