import { useState, type ReactNode } from "react";
import type { FeedbackDetail, FeedbackInboxItem } from "../api";
import { useFeedbackDetail } from "../hooks/use-feedback";
import {
  feedbackStageLabel,
  feedbackTargetLabel,
  feedbackTypeLabel,
  formatDateTime,
  handlerRoleLabel,
} from "../labels";
import { apiStatusMessage } from "../messages";
import { FeedbackAssignmentForm } from "./FeedbackAssignmentForm";
import { FeedbackConclusionForm } from "./FeedbackConclusionForm";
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

/** The detail union omits some fields for the plain projection, so each read stays guarded. */
function disputesOf(detail: FeedbackDetail): unknown[] {
  return "disputes" in detail ? detail.disputes : [];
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

function disputeFacts(entry: unknown, index: number): { title: string; details: string[] } {
  const title = `异议 ${index + 1}`;
  if (typeof entry !== "object" || entry === null) return { title, details: [] };
  const record = entry as Record<string, unknown>;
  const text = (key: string) => (typeof record[key] === "string" ? record[key] : undefined);
  const reason = text("reason");
  const recordedAt =
    text("recordedAt") ?? text("createdAt") ?? text("submittedAt") ?? text("disputedAt");
  return {
    title: reason ?? title,
    details: recordedAt ? [`记录时间 ${formatDateTime(recordedAt)}`] : [],
  };
}

function MaterialRevisions({ detail }: { detail: FeedbackDetail }) {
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
                <td>{revision.auditOutcome}</td>
                <td>{revision.visibleReasonSummary}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
    </>
  );
}

function DisputeSection({ disputes, stage }: { disputes: unknown[]; stage: string }) {
  const [open, setOpen] = useState(false);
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
          {open ? "收起异议" : `查看异议（${disputes.length}）`}
        </button>
      </div>
      {open ? (
        disputes.length === 0 ? (
          <p className="panel-hint">该反馈暂无异议。</p>
        ) : (
          <>
            <ul className="history-list">
              {disputes.map((entry, index) => {
                const facts = disputeFacts(entry, index);
                return (
                  <li key={index}>
                    <strong>{facts.title}</strong>
                    {facts.details.map((detail) => (
                      <span key={detail} className="history-detail">
                        {detail}
                      </span>
                    ))}
                  </li>
                );
              })}
            </ul>
            <p className="panel-hint">
              {stage === "in_progress"
                ? "异议已重新开启处理，可以重新记录结论或调整处理人。"
                : "异议已记录。"}
            </p>
          </>
        )
      ) : null}
    </section>
  );
}

function FeedbackFacts({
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
      {row("目标类型", detail.targetType ? feedbackTargetLabel(detail.targetType) : "未知")}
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
      {row("转派原因", detail.transferReason ?? "无")}
      {row(
        "待处理转派申请",
        pendingTransferRequest
          ? `${pendingTransferRequest.requestedBy.name} 于 ${formatDateTime(
              pendingTransferRequest.requestedAt,
            )} 申请：${pendingTransferRequest.reason}`
          : "无",
      )}
    </dl>
  );
}

/** FB-03 detail with the handling actions the inbox item opens. */
export function FeedbackDetailPanel({
  feedbackId,
  targetLabel,
  pendingTransferRequest,
}: {
  feedbackId: string;
  targetLabel?: string;
  pendingTransferRequest: PendingTransfer;
}) {
  const detail = useFeedbackDetail(feedbackId);

  if (detail.isPending) {
    return (
      <section className="panel">
        <LoadingScreen label="正在加载反馈详情…" />
      </section>
    );
  }

  if (detail.isError) {
    return (
      <section className="panel">
        <h2>反馈详情</h2>
        <div className="notice notice-error" role="alert">
          {apiStatusMessage(detail.error, "反馈详情加载失败，请重试。")}
          <button type="button" className="link-button" onClick={() => void detail.refetch()}>
            刷新详情
          </button>
        </div>
      </section>
    );
  }

  const value = detail.data;
  const disputes = disputesOf(value);
  return (
    <section className="panel">
      <div className="panel-heading">
        <h2>反馈详情</h2>
        <button type="button" className="button" onClick={() => void detail.refetch()}>
          刷新详情
        </button>
      </div>
      <FeedbackFacts
        detail={value}
        targetLabel={targetLabel}
        pendingTransferRequest={pendingTransferRequest}
      />
      <section className="feedback-section">
        <h3>处理历史</h3>
        {value.conclusion ? (
          <dl className="detail">
            {row("结论结果", value.conclusion.result)}
            {row("结论依据", value.conclusion.basis)}
            {row("需要修订", value.conclusion.needRevision ? "是" : "否")}
            {row("记录时间", formatDateTime(value.conclusion.recordedAt))}
          </dl>
        ) : null}
        {disputes.length > 0 ? (
          <p className="panel-hint">已有 {disputes.length} 条异议记录。</p>
        ) : null}
        {!value.conclusion && disputes.length === 0 ? (
          <p className="panel-hint">暂无处理记录。</p>
        ) : null}
      </section>
      <MaterialRevisions detail={value} />
      {value.revision === undefined ? (
        <section className="feedback-section">
          <h3>处理</h3>
          <p className="panel-hint">缺少可用的修订号，请刷新详情后再处理。</p>
        </section>
      ) : (
        <>
          <section className="feedback-section">
            <h3>分派</h3>
            <FeedbackAssignmentForm
              feedbackId={value.feedbackId ?? feedbackId}
              revision={value.revision}
            />
          </section>
          <section className="feedback-section">
            <h3>结论</h3>
            {value.stage === "replied" ? (
              <p className="panel-hint">该反馈已回复，提交人提出异议后可再次处理。</p>
            ) : (
              <FeedbackConclusionForm
                feedbackId={value.feedbackId ?? feedbackId}
                revision={value.revision}
              />
            )}
          </section>
        </>
      )}
      <DisputeSection disputes={disputes} stage={value.stage} />
    </section>
  );
}
