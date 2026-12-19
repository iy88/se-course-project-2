import { toast } from "@project2/ui/notifications";
import { NavigationIcon } from "@project2/ui/shell";
import { Link } from "@tanstack/react-router";
import { useState } from "react";
import { AccountAvatar } from "../components/Avatar";
import { LoadingScreen } from "../components/StatusPanel";
import {
  useApplication,
  useTeacherDecision,
  type ApplicationRecord,
  type DecisionAction,
} from "../hooks/use-applications";
import { applicationStatusLabels, fieldLabels, formatDateTime } from "../labels";
import { apiErrorMessage, isConflict } from "../messages";

function row(label: string, value: string) {
  return (
    <div className="detail-row">
      <dt>{label}</dt>
      <dd>{value}</dd>
    </div>
  );
}

function applicantAvatar(application: ApplicationRecord) {
  return (
    <div className="detail-row">
      <dt>{fieldLabels.avatar}</dt>
      <dd>
        <AccountAvatar account={application.applicant} size="detail" />
      </dd>
    </div>
  );
}

/** Applicant, status and statement come first; supporting fields follow. */
function ApplicationFacts({ application }: { application: ApplicationRecord }) {
  return (
    <dl className="detail">
      {applicantAvatar(application)}
      {row(fieldLabels.displayName, application.applicant.displayName)}
      {row(fieldLabels.email, application.applicant.email)}
      {row(fieldLabels.applicationStatus, applicationStatusLabels[application.applicationStatus])}
      {application.statement ? row(fieldLabels.statement, application.statement) : null}
      {row(fieldLabels.submittedAt, formatDateTime(application.submittedAt))}
      {application.decidedAt
        ? row(fieldLabels.decidedAt, formatDateTime(application.decidedAt))
        : null}
      {application.decidedBy ? row(fieldLabels.decidedBy, application.decidedBy.displayName) : null}
      {application.rejectionReason
        ? row(fieldLabels.rejectionReason, application.rejectionReason)
        : null}
    </dl>
  );
}

/** The reason input only appears after the operator chooses to reject. */
function RejectPanel({
  reason,
  error,
  pending,
  onReasonChange,
  onConfirm,
  onCancel,
}: {
  reason: string;
  error?: string;
  pending: boolean;
  onReasonChange: (next: string) => void;
  onConfirm: () => void;
  onCancel: () => void;
}) {
  return (
    <div className="reject-panel">
      <label className="field field-wide">
        <span>驳回理由（1—500 字）</span>
        <textarea
          rows={3}
          maxLength={500}
          value={reason}
          onChange={(event) => onReasonChange(event.target.value)}
        />
      </label>
      {error ? (
        <p className="notice notice-error" role="alert">
          {error}
        </p>
      ) : null}
      <div className="actions">
        <button
          type="button"
          className="button button-primary"
          disabled={pending}
          onClick={onConfirm}
        >
          确认驳回
        </button>
        <button type="button" className="button" disabled={pending} onClick={onCancel}>
          取消
        </button>
      </div>
    </div>
  );
}

function DecisionSection({
  pending,
  rejecting,
  busy,
  reason,
  reasonError,
  onApprove,
  onStartReject,
  onReasonChange,
  onConfirmReject,
  onCancelReject,
}: {
  pending: boolean;
  rejecting: boolean;
  busy: boolean;
  reason: string;
  reasonError?: string;
  onApprove: () => void;
  onStartReject: () => void;
  onReasonChange: (next: string) => void;
  onConfirmReject: () => void;
  onCancelReject: () => void;
}) {
  if (!pending) {
    return <p className="panel-hint">该申请已处理，不能再次决定。</p>;
  }
  if (rejecting) {
    return (
      <RejectPanel
        reason={reason}
        error={reasonError}
        pending={busy}
        onReasonChange={onReasonChange}
        onConfirm={onConfirmReject}
        onCancel={onCancelReject}
      />
    );
  }
  return (
    <div className="actions">
      <button type="button" className="button button-primary" disabled={busy} onClick={onApprove}>
        批准
      </button>
      <button type="button" className="button" disabled={busy} onClick={onStartReject}>
        驳回
      </button>
    </div>
  );
}

export function ApplicationDetailPage({ applicationId }: { applicationId: string }) {
  const application = useApplication(applicationId);
  const decision = useTeacherDecision();
  const [rejecting, setRejecting] = useState(false);
  const [reason, setReason] = useState("");
  const [reasonError, setReasonError] = useState<string | undefined>(undefined);
  const [needsRefresh, setNeedsRefresh] = useState(false);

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
    setNeedsRefresh(false);
    try {
      await decision.mutateAsync({
        applicationId: current.applicationId,
        action,
        expectedRevision: current.revision,
        reason: action === "reject" ? reason.trim() : undefined,
      });
      setReason("");
      setRejecting(false);
      toast.success(action === "approve" ? "已批准该申请。" : "已驳回该申请。");
    } catch (failure) {
      toast.error(apiErrorMessage(failure));
      if (isConflict(failure)) {
        setNeedsRefresh(true);
      }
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
            刷新详情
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
          className="navigation-icon-link back-link"
          aria-label="返回申请列表"
          title="返回申请列表"
        >
          <NavigationIcon name="back" />
        </Link>
      </div>
      <ApplicationFacts application={value} />
      {needsRefresh ? (
        <div className="notice notice-error" role="alert">
          <button type="button" className="link-button" onClick={() => void application.refetch()}>
            刷新详情
          </button>
        </div>
      ) : null}
      <DecisionSection
        pending={pending}
        rejecting={rejecting}
        busy={decision.isPending}
        reason={reason}
        reasonError={reasonError}
        onApprove={() => void decide("approve")}
        onStartReject={() => setRejecting(true)}
        onReasonChange={setReason}
        onConfirmReject={() => void decide("reject")}
        onCancelReject={() => {
          setRejecting(false);
          setReasonError(undefined);
        }}
      />
    </section>
  );
}
