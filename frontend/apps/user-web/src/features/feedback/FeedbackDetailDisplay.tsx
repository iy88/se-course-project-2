import { feedbackTransferReason, feedbackAuditOutcome } from "@project2/ui/feedback-labels";
import { NavigationIcon } from "@project2/ui/shell";
import { Link } from "@tanstack/react-router";
import type { ReactNode } from "react";
import type { FeedbackDetail } from "./api";
import {
  feedbackHandlerRoleLabel,
  feedbackTargetLabel,
  feedbackTypeLabel,
  formatFeedbackDateTime,
} from "./labels";
import { FeedbackTarget } from "./FeedbackTarget";
import { userFeedbackErrorMessage } from "./messages";

export function isFeedbackUnavailable(error: unknown): boolean {
  return (
    typeof error === "object" &&
    error !== null &&
    "status" in error &&
    (error.status === 403 || error.status === 404)
  );
}

function DetailRow({ label, children }: { label: string; children: ReactNode }) {
  return (
    <div className="detail-row">
      <dt>{label}</dt>
      <dd>{children}</dd>
    </div>
  );
}

export function FeedbackDetailUnavailable() {
  return (
    <section className="page">
      <header className="page-head">
        <h1>反馈详情</h1>
      </header>
      <div className="panel">
        <div className="notice notice-error" role="alert">
          该事项已失效或你暂无访问权限
        </div>
        <div className="actions">
          <Link
            to="/notifications"
            className="navigation-icon-link button button-secondary"
            aria-label="返回站内通知"
            title="返回站内通知"
          >
            <NavigationIcon name="notifications" />
          </Link>
          <Link
            to="/feedback"
            className="navigation-icon-link button button-secondary"
            aria-label="返回我的反馈"
            title="返回我的反馈"
          >
            <NavigationIcon name="feedback" />
          </Link>
        </div>
      </div>
    </section>
  );
}

export function FeedbackDetailLoading() {
  return (
    <section className="page">
      <header className="page-head">
        <h1>反馈详情</h1>
      </header>
      <div className="panel">
        <p className="maintenance-status" role="status">
          正在加载反馈详情…
        </p>
      </div>
    </section>
  );
}

export function FeedbackDetailLoadError({
  error,
  onRetry,
}: {
  error: unknown;
  onRetry: () => void;
}) {
  return (
    <section className="page">
      <header className="page-head">
        <h1>反馈详情</h1>
      </header>
      <div className="panel">
        <div className="notice notice-error" role="alert">
          {userFeedbackErrorMessage(error, "反馈详情加载失败，请重试。")}
        </div>
        <div className="actions">
          <button type="button" className="button" onClick={onRetry}>
            重试
          </button>
          <Link
            to="/notifications"
            className="navigation-icon-link button button-secondary"
            aria-label="返回站内通知"
            title="返回站内通知"
          >
            <NavigationIcon name="notifications" />
          </Link>
          <Link
            to="/feedback"
            className="navigation-icon-link button button-secondary"
            aria-label="返回我的反馈"
            title="返回我的反馈"
          >
            <NavigationIcon name="feedback" />
          </Link>
        </div>
      </div>
    </section>
  );
}

export function FeedbackReply({ detail }: { detail: FeedbackDetail }) {
  const reply = detail.conclusion;
  if (!reply || detail.stage !== "replied") return null;
  return (
    <section className="feedback-reply" aria-labelledby="feedback-reply-title">
      <div className="panel-heading">
        <h2 id="feedback-reply-title">处理回复</h2>
        <time dateTime={reply.recordedAt}>{formatFeedbackDateTime(reply.recordedAt)}</time>
      </div>
      <p className="feedback-reply-result">{reply.result}</p>
      <dl className="feedback-reply-facts">
        <dt>处理依据</dt>
        <dd>{reply.basis}</dd>
        <dt>修订结论</dt>
        <dd>
          <strong className="feedback-revision" data-required={reply.needRevision}>
            {reply.needRevision ? "需要修订" : "无需修订"}
          </strong>
        </dd>
      </dl>
    </section>
  );
}

export function FeedbackFacts({ detail }: { detail: FeedbackDetail }) {
  const assignee = detail.assignee;
  const version =
    "targetVersion" in detail ? detail.targetVersion : detail.evidenceSummary.versionId;
  return (
    <>
      <div className="panel-heading">
        <h2>反馈对象</h2>
        <span className="feedback-category">{feedbackTypeLabel(detail.type)}</span>
      </div>
      <FeedbackTarget detail={detail} label={feedbackTargetLabel(detail.targetType)} />
      {"description" in detail && detail.description ? (
        <div className="feedback-description">
          <h3>提交说明</h3>
          <p>{detail.description}</p>
        </div>
      ) : null}
      <details className="feedback-metadata">
        <summary>处理信息与编号</summary>
        <dl className="detail">
          <DetailRow label="当前处理人">
            {assignee ? `${assignee.name}（${feedbackHandlerRoleLabel(assignee.role)}）` : "未分派"}
          </DetailRow>
          {detail.transferReason ? (
            <DetailRow label="转派原因">
              {feedbackTransferReason(detail.transferReason, Boolean(assignee))}
            </DetailRow>
          ) : null}
          <DetailRow label="反馈编号">{detail.feedbackId}</DetailRow>
          {version ? <DetailRow label="目标版本">{version}</DetailRow> : null}
          <DetailRow label="证据总数">{detail.evidenceSummary.count} 条</DetailRow>
        </dl>
      </details>
    </>
  );
}

export function FeedbackHistoryPanel({ detail }: { detail: FeedbackDetail }) {
  const disputes = "disputes" in detail ? detail.disputes : [];
  const conclusion = detail.conclusion;
  if (!disputes.length && (!conclusion || detail.stage === "replied")) return null;
  const history = disputes.map(({ reason, disputedAt }) => ({
    title: "提出异议",
    recordedAt: disputedAt,
    content: <p>{reason}</p>,
  }));
  if (conclusion) {
    history.push({
      title: detail.stage === "replied" ? "已回复" : "上次回复",
      recordedAt: conclusion.recordedAt,
      content:
        detail.stage === "replied" ? (
          <a href="#feedback-reply-title">查看回复</a>
        ) : (
          <dl className="detail">
            <DetailRow label="回复内容">{conclusion.result}</DetailRow>
            <DetailRow label="处理依据">{conclusion.basis}</DetailRow>
            <DetailRow label="需要修订">{conclusion.needRevision ? "是" : "否"}</DetailRow>
          </dl>
        ),
    });
  }
  history.sort((left, right) => Date.parse(left.recordedAt) - Date.parse(right.recordedAt));
  return (
    <section className="feedback-section">
      <h3>处理历史</h3>
      <ol className="history-timeline" role="list">
        {history.map((entry, index) => (
          <li className="history-timeline-entry" key={index}>
            <div className="maintenance-history-heading">
              <strong>{entry.title}</strong>
              <time className="maintenance-history-meta" dateTime={entry.recordedAt}>
                {formatFeedbackDateTime(entry.recordedAt)}
              </time>
            </div>
            {entry.content}
          </li>
        ))}
      </ol>
    </section>
  );
}

type MaterialRevision = {
  materialId: string;
  currentAvailableVersion: { versionId: string; versionNote?: string } | null;
  candidateVersion: { versionId: string; versionNote?: string };
  auditOutcome: string;
  visibleReasonSummary: string;
};

function versionText(version: { versionId: string; versionNote?: string } | null): string {
  if (!version) return "无";
  return version.versionNote ? `${version.versionId}（${version.versionNote}）` : version.versionId;
}

export function MaterialRevisions({ revisions }: { revisions: readonly MaterialRevision[] }) {
  if (revisions.length === 0) return null;
  return (
    <section className="feedback-section">
      <h3>关联资料修订</h3>
      <div
        className="maintenance-table-scroll"
        role="region"
        aria-label="关联资料修订"
        tabIndex={0}
      >
        <table className="maintenance-table">
          <caption className="visually-hidden">关联资料修订</caption>
          <thead>
            <tr>
              <th scope="col">资料</th>
              <th scope="col">当前可用版本</th>
              <th scope="col">候选版本</th>
              <th scope="col">审核结果</th>
              <th scope="col">原因摘要</th>
            </tr>
          </thead>
          <tbody>
            {revisions.map((revision) => (
              <tr key={revision.materialId}>
                <td>{revision.materialId}</td>
                <td>{versionText(revision.currentAvailableVersion)}</td>
                <td>{versionText(revision.candidateVersion)}</td>
                <td>{feedbackAuditOutcome(revision.auditOutcome)}</td>
                <td>{revision.visibleReasonSummary}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
    </section>
  );
}
