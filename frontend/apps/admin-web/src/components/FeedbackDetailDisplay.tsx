import { feedbackTransferReason, feedbackAuditOutcome } from "@project2/ui/feedback-labels";
import { parseFeedbackSearch } from "../search";
import { NavigationIcon } from "@project2/ui/shell";
import { ApiError, type FeedbackDispute } from "@project2/api-client";
import { Link, useSearch } from "@tanstack/react-router";
import { useState, type ReactNode } from "react";
import type { FeedbackDetail, FeedbackInboxItem } from "../api";
import {
  feedbackStageLabel,
  feedbackTargetLabel,
  feedbackTypeLabel,
  formatDateTime,
  handlerRoleLabel,
} from "../labels";
import { apiStatusMessage } from "../messages";
import { LoadingScreen } from "./StatusPanel";

type PendingTransfer = FeedbackInboxItem["pendingTransferRequest"];

function row(label: string, value: ReactNode) {
  return (
    <div className="detail-row">
      <dt>{label}</dt>
      <dd>{value}</dd>
    </div>
  );
}

function disputesOf(detail: FeedbackDetail): readonly FeedbackDispute[] | undefined {
  return "disputes" in detail ? detail.disputes : undefined;
}

function targetVersionOf(detail: FeedbackDetail): string | undefined {
  return "targetVersion" in detail ? detail.targetVersion : undefined;
}

function descriptionOf(detail: FeedbackDetail): string | undefined {
  return "description" in detail ? detail.description : undefined;
}

function materialRevisionsOf(detail: FeedbackDetail) {
  return "materialRevisions" in detail ? detail.materialRevisions : [];
}

function versionText(version: { versionId: string; versionNote?: string } | null): string {
  if (!version) return "无";
  return version.versionNote ? `${version.versionId}（${version.versionNote}）` : version.versionId;
}

function disputeFacts(entry: FeedbackDispute): { title: string; details: string[] } {
  return {
    title: entry.reason,
    details: [`记录时间 ${formatDateTime(entry.disputedAt)}`],
  };
}

export function FeedbackDetailLoadingPanel() {
  return (
    <section className="panel">
      <LoadingScreen label="正在加载反馈详情…" />
    </section>
  );
}

function FeedbackBackLink() {
  const search = parseFeedbackSearch(useSearch({ strict: false }));
  return (
    <Link
      to="/feedback"
      search={search}
      className="navigation-icon-link button button-secondary button-sm"
      aria-label="返回反馈列表"
      title="返回反馈列表"
    >
      <NavigationIcon name="back" />
    </Link>
  );
}

export function FeedbackDetailHeader() {
  return (
    <div className="panel-heading">
      <h2>反馈详情</h2>
      <FeedbackBackLink />
    </div>
  );
}

export function FeedbackDetailErrorPanel({
  error,
  onRefresh,
}: {
  error: unknown;
  onRefresh: () => void;
}) {
  const errorStatus = error instanceof ApiError ? error.status : undefined;
  return (
    <section className="panel">
      <h2>反馈详情</h2>
      <div className="notice notice-error" role="alert">
        {apiStatusMessage(error, "反馈详情加载失败，请重试。")}
        <button type="button" className="link-button" onClick={onRefresh}>
          刷新详情
        </button>
      </div>
      {errorStatus === 403 || errorStatus === 404 ? (
        <p className="panel-hint">该事项已失效或你暂无访问权限</p>
      ) : null}
      <div className="actions">
        <FeedbackBackLink />
        <Link
          to="/notifications"
          className="navigation-icon-link button button-secondary button-sm"
          aria-label="返回站内通知"
          title="返回站内通知"
        >
          <NavigationIcon name="notifications" />
        </Link>
      </div>
    </section>
  );
}

export function FeedbackFacts({
  detail,
  targetLabel,
  pendingTransferRequest,
}: {
  detail: FeedbackDetail;
  targetLabel?: string;
  pendingTransferRequest: PendingTransfer;
}) {
  const assignee = detail.assignee;
  const evidence = detail.evidenceSummary;
  return (
    <dl className="detail">
      {row("反馈编号", detail.feedbackId)}
      {row("目标", targetLabel ?? "未知")}
      {row("目标类型", feedbackTargetLabel(detail.targetType))}
      {row("反馈类型", feedbackTypeLabel(detail.type))}
      {row("阶段", feedbackStageLabel(detail.stage))}
      {row(
        "当前处理人",
        assignee ? `${assignee.name}（${handlerRoleLabel(assignee.role)}）` : "未分派",
      )}
      {row(
        "证据摘要",
        `${evidence.count} 条${evidence.versionId ? `（版本 ${evidence.versionId}）` : ""}`,
      )}
      {targetVersionOf(detail) ? row("目标版本", targetVersionOf(detail)) : null}
      {descriptionOf(detail) ? row("提交说明", descriptionOf(detail)) : null}
      {row("转派原因", feedbackTransferReason(detail.transferReason, Boolean(assignee)))}
      {row(
        "待处理转派申请",
        pendingTransferRequest === undefined
          ? "未知（请从反馈列表打开该反馈）"
          : pendingTransferRequest === null
            ? "无"
            : `${pendingTransferRequest.requestedBy.name} 于 ${formatDateTime(
                pendingTransferRequest.requestedAt,
              )} 申请：${pendingTransferRequest.reason}`,
      )}
    </dl>
  );
}

export function FeedbackHistorySection({ detail }: { detail: FeedbackDetail }) {
  const disputes = disputesOf(detail);
  const hasHistory = detail.conclusion !== null || (disputes?.length ?? 0) > 0;
  return (
    <section className="feedback-section">
      <h3>处理历史</h3>
      {hasHistory ? (
        <ol className="history-timeline" role="list">
          {detail.conclusion ? (
            <li className="history-timeline-entry">
              <div className="maintenance-history-heading">
                <strong>记录处理结论</strong>
                <time className="maintenance-history-meta" dateTime={detail.conclusion.recordedAt}>
                  {formatDateTime(detail.conclusion.recordedAt)}
                </time>
              </div>
              <dl className="detail">
                {row("结论结果", detail.conclusion.result)}
                {row("结论依据", detail.conclusion.basis)}
                {row("需要修订", detail.conclusion.needRevision ? "是" : "否")}
              </dl>
            </li>
          ) : null}
          {disputes !== undefined && disputes.length > 0 ? (
            <li className="history-timeline-entry">
              <strong>异议记录</strong>
              <p>已有 {disputes.length} 条异议记录。</p>
            </li>
          ) : null}
        </ol>
      ) : (
        <p className="panel-hint">
          {disputes === undefined ? "当前详情未提供异议记录。" : "暂无处理记录。"}
        </p>
      )}
    </section>
  );
}

export function MaterialRevisions({ detail }: { detail: FeedbackDetail }) {
  const revisions = materialRevisionsOf(detail);
  if (revisions.length === 0) return null;
  return (
    <>
      <h3>关联资料修订</h3>
      <div
        className="table-scroll"
        role="region"
        aria-labelledby="feedback-material-caption"
        tabIndex={0}
      >
        <table className="table">
          <caption id="feedback-material-caption" className="visually-hidden">
            关联资料修订
          </caption>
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
    </>
  );
}

export function DisputeSection({ detail }: { detail: FeedbackDetail }) {
  const [open, setOpen] = useState(false);
  const disputes = disputesOf(detail);
  return (
    <section className="feedback-section">
      <h3>异议</h3>
      <div className="actions">
        <button
          type="button"
          className="button"
          aria-expanded={open}
          onClick={() => setOpen((current) => !current)}
        >
          {open
            ? "收起异议"
            : disputes === undefined
              ? "查看异议"
              : `查看异议（${disputes.length}）`}
        </button>
      </div>
      {open ? (
        disputes === undefined ? (
          <p className="panel-hint">当前详情未提供异议记录。</p>
        ) : disputes.length === 0 ? (
          <p className="panel-hint">该反馈暂无异议。</p>
        ) : (
          <>
            <ul className="history-list">
              {disputes.map((entry, index) => {
                const facts = disputeFacts(entry);
                return (
                  <li key={index}>
                    <strong>{facts.title}</strong>
                    {facts.details.map((item) => (
                      <span key={item} className="history-detail">
                        {item}
                      </span>
                    ))}
                  </li>
                );
              })}
            </ul>
            <p className="panel-hint">
              {detail.stage === "in_progress"
                ? "异议已重新开启处理，可以重新记录结论或调整处理人。"
                : "异议已记录。"}
            </p>
          </>
        )
      ) : null}
    </section>
  );
}
