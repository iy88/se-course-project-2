import { NavigationIcon } from "@project2/ui/shell";
import { Link } from "@tanstack/react-router";
import type { ReactNode } from "react";
import type { FeedbackDetail } from "./api";
import {
  feedbackHandlerRoleLabel,
  feedbackStageLabel,
  feedbackTargetLabel,
  feedbackTypeLabel,
  formatFeedbackDateTime,
} from "./labels";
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

function disputeFacts(entry: unknown) {
  const record =
    typeof entry === "object" && entry !== null ? (entry as Record<string, unknown>) : {};
  const recordedAt = [
    record.recordedAt,
    record.createdAt,
    record.submittedAt,
    record.disputedAt,
  ].find((value): value is string => typeof value === "string");
  return { recordedAt, reason: typeof record.reason === "string" ? record.reason : undefined };
}

export function FeedbackFacts({
  feedbackId,
  detail,
}: {
  feedbackId: string;
  detail: FeedbackDetail;
}) {
  const description = "description" in detail ? detail.description : undefined;
  const targetVersion = "targetVersion" in detail ? detail.targetVersion : undefined;
  const assignee = detail.assignee;
  return (
    <dl className="detail">
      <DetailRow label="反馈编号">{detail.feedbackId ?? feedbackId}</DetailRow>
      <DetailRow label="目标类型">{feedbackTargetLabel(detail.targetType)}</DetailRow>
      <DetailRow label="反馈类型">{feedbackTypeLabel(detail.type)}</DetailRow>
      <DetailRow label="阶段">{feedbackStageLabel(detail.stage)}</DetailRow>
      <DetailRow label="当前处理人">
        {assignee ? `${assignee.name}（${feedbackHandlerRoleLabel(assignee.role)}）` : "未分派"}
      </DetailRow>
      <DetailRow label="转派原因">{detail.transferReason ?? "无"}</DetailRow>
      <DetailRow label="证据摘要">
        {detail.evidenceSummary.count} 条
        {detail.evidenceSummary.versionId ? `（版本 ${detail.evidenceSummary.versionId}）` : ""}
      </DetailRow>
      {targetVersion ? <DetailRow label="目标版本">{targetVersion}</DetailRow> : null}
      {description ? <DetailRow label="提交说明">{description}</DetailRow> : null}
    </dl>
  );
}

export function FeedbackHistoryPanel({ detail }: { detail: FeedbackDetail }) {
  const disputes = "disputes" in detail ? detail.disputes : [];
  const conclusion = detail.conclusion;
  const events = disputes.map((entry, index) => {
    const { reason, recordedAt } = disputeFacts(entry);
    return {
      key: `dispute-${index}`,
      title: "提出异议",
      recordedAt,
      content: reason ? <p>{reason}</p> : null,
    };
  });
  const history = [
    ...(conclusion
      ? [
          {
            key: "conclusion",
            title: "记录处理结论",
            recordedAt: conclusion.recordedAt,
            content: (
              <dl className="detail">
                <DetailRow label="结论结果">{conclusion.result}</DetailRow>
                <DetailRow label="结论依据">{conclusion.basis}</DetailRow>
                <DetailRow label="需要修订">{conclusion.needRevision ? "是" : "否"}</DetailRow>
              </dl>
            ),
          },
        ]
      : []),
    ...events,
  ].sort(
    (left, right) =>
      (Date.parse(left.recordedAt ?? "") || Infinity) -
      (Date.parse(right.recordedAt ?? "") || Infinity),
  );
  return (
    <section className="feedback-section">
      <h3>处理历史</h3>
      {history.length ? (
        <ol className="history-timeline" role="list">
          {history.map((entry) => (
            <li className="history-timeline-entry" key={entry.key}>
              <div className="maintenance-history-heading">
                <strong>{entry.title}</strong>
                {entry.recordedAt ? (
                  <time className="maintenance-history-meta" dateTime={entry.recordedAt}>
                    {formatFeedbackDateTime(entry.recordedAt)}
                  </time>
                ) : null}
              </div>
              {entry.content}
            </li>
          ))}
        </ol>
      ) : (
        <p className="panel-hint">暂无处理记录。</p>
      )}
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
                <td>{revision.auditOutcome}</td>
                <td>{revision.visibleReasonSummary}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
    </section>
  );
}
