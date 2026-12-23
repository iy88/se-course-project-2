import { NavigationIcon } from "@project2/ui/shell";
import { useRouter } from "@tanstack/react-router";
import { TeacherFeedbackActions } from "../features/feedback/TeacherFeedbackActions";
import { isFeedbackUuid, type FeedbackDetail } from "../features/feedback/api";
import { FeedbackDisputeSection } from "../features/feedback/FeedbackDisputeForm";
import {
  FeedbackDetailLoadError,
  FeedbackDetailLoading,
  FeedbackDetailUnavailable,
  FeedbackFacts,
  FeedbackReply,
  FeedbackHistoryPanel,
  MaterialRevisions,
  isFeedbackUnavailable,
} from "../features/feedback/FeedbackDetailDisplay";
import { feedbackStageLabel } from "../features/feedback/labels";
import "../features/feedback/feedback-detail.css";
import { useFeedbackDetail, useFeedbackIdentity } from "../features/feedback/hooks";

function isTeacherAssignment(value: FeedbackDetail, accountId: string) {
  return (
    value.assignee?.id === accountId &&
    ("evidence" in value || "materialRevisions" in value) &&
    value.targetType !== "answer" &&
    value.targetType !== "citation"
  );
}

export function FeedbackDetailPage({ feedbackId }: { feedbackId: string }) {
  const router = useRouter();
  function goBack() {
    if (router.history.canGoBack()) {
      router.history.back();
    } else {
      void router.navigate({ to: "/feedback", replace: true });
    }
  }

  const identity = useFeedbackIdentity();
  const validId = isFeedbackUuid(feedbackId);
  const detail = useFeedbackDetail(identity, validId ? feedbackId : "");

  if (!validId) return <FeedbackDetailUnavailable />;
  if (detail.isPending) return <FeedbackDetailLoading />;
  if (detail.isError && isFeedbackUnavailable(detail.error)) {
    return <FeedbackDetailUnavailable />;
  }
  if (detail.isError) {
    return <FeedbackDetailLoadError error={detail.error} onRetry={() => void detail.refetch()} />;
  }

  const value = detail.data;
  if (!value) return <FeedbackDetailUnavailable />;
  const revisions = "materialRevisions" in value ? value.materialRevisions : [];
  const assigned =
    identity?.accessLevel === "TEACHER" && isTeacherAssignment(value, identity.accountId);
  const canDispute = !("evidence" in value) && "canDispute" in value && value.canDispute;

  return (
    <section className="page">
      <header className="page-head">
        <div className="feedback-detail-heading">
          <div className="feedback-heading-title">
            <h1>反馈详情</h1>
            <span className="feedback-stage" data-stage={value.stage}>
              {feedbackStageLabel(value.stage)}
            </span>
          </div>
          <button
            type="button"
            className="navigation-icon-link button button-secondary"
            aria-label="返回上一页"
            title="返回上一页"
            onClick={goBack}
          >
            <NavigationIcon name="back" />
          </button>
        </div>
      </header>
      <FeedbackReply detail={value} />
      <div className="panel feedback-content">
        <FeedbackFacts detail={value} />
        <FeedbackHistoryPanel detail={value} />
        <MaterialRevisions revisions={revisions} />
        {assigned && (
          <TeacherFeedbackActions key={value.feedbackId} detail={value} identity={identity} />
        )}
        <FeedbackDisputeSection
          feedbackId={value.feedbackId}
          identity={identity}
          canDispute={canDispute}
        />
      </div>
    </section>
  );
}
