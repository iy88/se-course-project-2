import { ReadOnlyEvidence } from "./ReadOnlyEvidence";
import { toast } from "@project2/ui/notifications";
import { useState } from "react";
import type { FeedbackDetail, FeedbackInboxItem } from "../api";
import { useFeedbackAcceptance, useFeedbackDetail } from "../hooks/use-feedback";
import { apiStatusMessage } from "../messages";
import { sessionIdentity, useSessionState } from "../session";
import { FeedbackAssignmentForm } from "./FeedbackAssignmentForm";
import { FeedbackConclusionForm } from "./FeedbackConclusionForm";
import {
  DisputeSection,
  FeedbackDetailErrorPanel,
  FeedbackDetailHeader,
  FeedbackDetailLoadingPanel,
  FeedbackFacts,
  FeedbackHistorySection,
  MaterialRevisions,
} from "./FeedbackDetailDisplay";

type PendingTransfer = FeedbackInboxItem["pendingTransferRequest"];

function AcceptanceSection({ feedbackId, revision }: { feedbackId: string; revision: number }) {
  const acceptance = useFeedbackAcceptance();
  const [error, setError] = useState<string>();
  async function accept() {
    setError(undefined);
    try {
      await acceptance.mutateAsync({ feedbackId, expectedRevision: revision });
      toast.success("已受理反馈。");
    } catch (failure) {
      setError(apiStatusMessage(failure, "受理未完成，请重试。"));
    }
  }
  return (
    <section className="feedback-section">
      <h3>受理</h3>
      {error ? (
        <p className="notice notice-error" role="alert">
          {error}
        </p>
      ) : null}
      <div className="actions">
        <button
          type="button"
          className="button button-primary"
          disabled={acceptance.isPending}
          onClick={() => void accept()}
        >
          {acceptance.isPending ? "正在受理…" : "受理反馈"}
        </button>
      </div>
    </section>
  );
}

function FeedbackHandlingSection({
  feedbackId,
  revision,
  stage,
  qa,
  assignee,
  currentAccountId,
}: {
  feedbackId: string;
  revision: number | undefined;
  stage: string;
  qa: boolean;
  assignee: FeedbackDetail["assignee"];
  currentAccountId: string | undefined;
}) {
  if (revision === undefined) {
    return (
      <section className="feedback-section">
        <h3>处理</h3>
        <p className="panel-hint">缺少可用的修订号，请刷新详情后再处理。</p>
      </section>
    );
  }
  const isHandler = currentAccountId !== undefined && currentAccountId === assignee?.id;
  const canAccept = isHandler && stage === "pending";
  const canConclude = isHandler && stage === "in_progress";
  return (
    <>
      {canAccept ? <AcceptanceSection feedbackId={feedbackId} revision={revision} /> : null}
      <section className="feedback-section">
        <h3>分派</h3>
        <FeedbackAssignmentForm
          key={feedbackId}
          feedbackId={feedbackId}
          revision={revision}
          qa={qa}
        />
      </section>
      {canConclude || stage === "replied" ? (
        <section className="feedback-section">
          <h3>结论</h3>
          {canConclude ? (
            <FeedbackConclusionForm feedbackId={feedbackId} revision={revision} />
          ) : (
            <p className="panel-hint">该反馈已回复，提交人提出异议后可再次处理。</p>
          )}
        </section>
      ) : null}
    </>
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
  const session = useSessionState();
  const identity = sessionIdentity(session);

  if (detail.isPending) return <FeedbackDetailLoadingPanel />;
  if (detail.isError) {
    return (
      <FeedbackDetailErrorPanel error={detail.error} onRefresh={() => void detail.refetch()} />
    );
  }

  const value = detail.data;
  return (
    <section className="panel">
      <FeedbackDetailHeader />
      <FeedbackFacts
        detail={value}
        targetLabel={targetLabel}
        pendingTransferRequest={pendingTransferRequest}
      />
      {!detail.isFetching && value.feedbackId === feedbackId ? (
        <ReadOnlyEvidence detail={value} accountId={identity?.accountId} />
      ) : null}
      <FeedbackHistorySection detail={value} />
      <MaterialRevisions detail={value} />
      <FeedbackHandlingSection
        feedbackId={value.feedbackId}
        revision={value.revision}
        qa={value.targetType === "answer" || value.targetType === "citation"}
        stage={value.stage}
        assignee={value.assignee}
        currentAccountId={identity?.accountId}
      />
      <DisputeSection detail={value} />
    </section>
  );
}
