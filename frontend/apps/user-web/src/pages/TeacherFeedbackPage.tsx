import { useQuery } from "@tanstack/react-query";
import { Link } from "@tanstack/react-router";
import { useState } from "react";
import { TeacherWorkspaceTabs } from "../components/TeacherWorkspaceTabs";
import { type InboxStage, userFeedbackApi } from "../features/feedback/api";
import { useFeedbackIdentity, feedbackKey } from "../features/feedback/hooks";
import {
  feedbackStageLabel,
  feedbackTypeLabel,
  formatFeedbackDateTime,
} from "../features/feedback/labels";
import { userFeedbackErrorMessage } from "../features/feedback/messages";
import { FeedbackListPagination } from "./FeedbackListPage";

export function TeacherFeedbackPage() {
  const identity = useFeedbackIdentity();
  const [stage, setStage] = useState<InboxStage | "">("");
  const [page, setPage] = useState(1);
  const query = { page, size: 20, ...(stage ? { stage } : {}) };
  const list = useQuery({
    queryKey: feedbackKey(identity, "inbox", query),
    queryFn: () => userFeedbackApi.inbox(query),
    enabled: identity?.accessLevel === "TEACHER",
    retry: false,
  });
  const data = list.data;
  return (
    <section className="page">
      <header className="page-head">
        <h1>反馈处理</h1>
        <p className="lead">查看分派给你的课程和资料反馈，受理后向提交人回复处理结论。</p>
        <TeacherWorkspaceTabs active="feedback" />
      </header>
      <div className="panel">
        <div className="panel-heading">
          <h2>分派给我</h2>
          <button
            type="button"
            className="button button-secondary button-sm"
            disabled={list.isFetching}
            onClick={() => void list.refetch()}
          >
            刷新
          </button>
        </div>
        <div className="tab-bar" aria-label="反馈阶段" role="group">
          {(["", "pending", "in_progress"] as const).map((value) => (
            <button
              key={value}
              type="button"
              aria-pressed={stage === value}
              className={stage === value ? "tab-button is-active" : "tab-button"}
              onClick={() => {
                setPage(1);
                setStage(value);
              }}
            >
              {value ? feedbackStageLabel(value) : "全部"}
            </button>
          ))}
        </div>
        {list.isPending && <p role="status">正在加载反馈…</p>}
        {list.isError ? (
          <p role="alert" className="notice notice-error">
            {userFeedbackErrorMessage(list.error, "反馈加载失败，请刷新重试。")}
          </p>
        ) : (
          data && (
            <>
              {!data.items.length && (
                <p className="maintenance-empty">
                  {stage || page > 1 ? "暂无符合条件的反馈。" : "暂无分派给你的反馈。"}
                </p>
              )}
              <ul className="course-list" aria-label="分派给我的反馈">
                {data.items.map((item) => (
                  <li key={item.feedbackId} className="course-row">
                    <div>
                      <h3>{item.targetLabel}</h3>
                      <p className="muted">
                        {feedbackTypeLabel(item.type)} · {feedbackStageLabel(item.stage)} · 更新于{" "}
                        {formatFeedbackDateTime(item.updatedAt)}
                      </p>
                      {item.pendingTransferRequest && (
                        <p>等待管理员转派，申请原因为{item.pendingTransferRequest.reason}</p>
                      )}
                    </div>
                    <Link
                      to="/feedback/$feedbackId"
                      params={{ feedbackId: item.feedbackId }}
                      className="button button-secondary button-sm"
                    >
                      处理反馈
                    </Link>
                  </li>
                ))}
              </ul>
              {(data.total > 0 || page > 1) && (
                <FeedbackListPagination
                  label="反馈处理分页"
                  page={page}
                  displayedPage={data.page}
                  pageCount={Math.max(1, Math.ceil(data.total / data.size))}
                  total={data.total}
                  setPage={setPage}
                />
              )}
            </>
          )
        )}
      </div>
    </section>
  );
}
