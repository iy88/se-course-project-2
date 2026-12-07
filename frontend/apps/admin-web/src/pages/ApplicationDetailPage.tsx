import { Link } from "@tanstack/react-router";
import { useState } from "react";
import { LoadingScreen, Notice } from "../components/StatusPanel";
import {
  useApplication,
  useTeacherDecision,
  type ApplicationRecord,
  type DecisionAction,
} from "../hooks/use-applications";
import { applicationSourceLabels, applicationStatusLabels, formatDateTime } from "../labels";
import { apiErrorMessage } from "../messages";

function row(label: string, value: string) {
  return (
    <div className="detail-row">
      <dt>{label}</dt>
      <dd>{value}</dd>
    </div>
  );
}

function ApplicationFacts({ application }: { application: ApplicationRecord }) {
  return (
    <dl className="detail">
      {row("申请人", application.applicant.displayName)}
      {row("邮箱", application.applicant.email)}
      {row("来源", applicationSourceLabels[application.source])}
      {row("状态", applicationStatusLabels[application.applicationStatus])}
      {application.statement ? row("申请说明", application.statement) : null}
      {row("提交时间", formatDateTime(application.submittedAt))}
      {application.decidedAt ? row("决定时间", formatDateTime(application.decidedAt)) : null}
      {application.decidedBy ? row("决定人", application.decidedBy.displayName) : null}
      {application.rejectionReason ? row("驳回理由", application.rejectionReason) : null}
      {row("修订号", String(application.revision))}
    </dl>
  );
}

function DecisionPanel({
  reason,
  reasonError,
  pendingAction,
  onReasonChange,
  onDecide,
}: {
  reason: string;
  reasonError?: string;
  pendingAction: boolean;
  onReasonChange: (next: string) => void;
  onDecide: (action: DecisionAction) => void;
}) {
  return (
    <>
      <label className="field field-wide">
        <span>驳回理由（驳回时必填，1—500 字）</span>
        <textarea
          rows={3}
          maxLength={500}
          value={reason}
          onChange={(event) => onReasonChange(event.target.value)}
        />
      </label>
      {reasonError ? <Notice>{reasonError}</Notice> : null}
      <div className="actions">
        <button
          type="button"
          className="button button-primary"
          disabled={pendingAction}
          onClick={() => onDecide("approve")}
        >
          批准
        </button>
        <button
          type="button"
          className="button"
          disabled={pendingAction}
          onClick={() => onDecide("reject")}
        >
          驳回
        </button>
      </div>
    </>
  );
}

export function ApplicationDetailPage({ applicationId }: { applicationId: string }) {
  const application = useApplication(applicationId);
  const decision = useTeacherDecision();
  const [reason, setReason] = useState("");
  const [reasonError, setReasonError] = useState<string | undefined>(undefined);
  const [error, setError] = useState<unknown>(undefined);
  const [notice, setNotice] = useState<string | undefined>(undefined);

  async function decide(action: DecisionAction) {
    const current = application.data;
    if (!current) {
      return;
    }
    // The contract requires 1—500 characters for a rejection reason.
    if (action === "reject" && reason.trim() === "") {
      setReasonError("请填写驳回理由（1—500 字）。");
      return;
    }
    setReasonError(undefined);
    setError(undefined);
    setNotice(undefined);
    try {
      await decision.mutateAsync({
        applicationId: current.applicationId,
        action,
        expectedRevision: current.revision,
        reason: action === "reject" ? reason.trim() : undefined,
      });
      setReason("");
      setNotice(action === "approve" ? "已批准该申请。" : "已驳回该申请。");
    } catch (failure) {
      setError(failure);
    }
  }

  if (application.isPending) {
    return <LoadingScreen label="正在加载申请…" />;
  }

  if (application.isError) {
    return (
      <section className="panel">
        <h2>申请详情</h2>
        <div className="notice notice-error" role="alert">
          {apiErrorMessage(application.error, "申请详情加载失败，请重试。")}
          <button type="button" className="link-button" onClick={() => void application.refetch()}>
            重试
          </button>
        </div>
      </section>
    );
  }

  const value = application.data;
  const pending = value.applicationStatus === "PENDING";
  return (
    <section className="panel">
      <div className="panel-heading">
        <h2>申请详情</h2>
        <Link
          to="/teacher-applications"
          search={{ page: 1, size: 20, sort: "submittedAt,asc" }}
          className="link"
        >
          返回申请列表
        </Link>
      </div>
      <ApplicationFacts application={value} />
      {notice ? <Notice tone="info">{notice}</Notice> : null}
      {error ? (
        <div className="notice notice-error" role="alert">
          {apiErrorMessage(error)}
          <button type="button" className="link-button" onClick={() => void application.refetch()}>
            刷新详情
          </button>
        </div>
      ) : null}
      {pending ? (
        <DecisionPanel
          reason={reason}
          reasonError={reasonError}
          pendingAction={decision.isPending}
          onReasonChange={setReason}
          onDecide={(action) => void decide(action)}
        />
      ) : (
        <p className="panel-hint">该申请已处理，不能再次决定。</p>
      )}
    </section>
  );
}
