import { NavigationIcon } from "@project2/ui/shell";
import { Link } from "@tanstack/react-router";
import { isFeedbackUuid } from "../features/feedback/api";
import { FeedbackDisputeSection } from "../features/feedback/FeedbackDisputeForm";
import {
  FeedbackDetailLoadError,
  FeedbackDetailLoading,
  FeedbackDetailUnavailable,
  FeedbackFacts,
  FeedbackHistoryPanel,
  MaterialRevisions,
  isFeedbackUnavailable,
} from "../features/feedback/FeedbackDetailDisplay";
import { useFeedbackDetail, useFeedbackIdentity } from "../features/feedback/hooks";

export function FeedbackDetailPage({ feedbackId }: { feedbackId: string }) {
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
  const canDispute = "canDispute" in value && value.canDispute;

  return (
    <section className="page">
      <header className="page-head">
        <h1>反馈详情</h1>
        <p className="lead">查看反馈进展、处理结论与异议记录。</p>
      </header>
      <div className="panel">
        <div className="panel-heading">
          <h2>反馈详情</h2>
          <div className="actions">
            <button
              type="button"
              className="button button-secondary button-sm"
              onClick={() => void detail.refetch()}
            >
              刷新详情
            </button>
            <Link
              to="/notifications"
              className="navigation-icon-link button button-secondary button-sm"
              aria-label="返回站内通知"
              title="返回站内通知"
            >
              <NavigationIcon name="notifications" />
            </Link>
            <Link
              to="/feedback"
              className="navigation-icon-link button button-secondary button-sm"
              aria-label="返回我的反馈"
              title="返回我的反馈"
            >
              <NavigationIcon name="feedback" />
            </Link>
          </div>
        </div>
        <FeedbackFacts feedbackId={feedbackId} detail={value} />
        <FeedbackHistoryPanel detail={value} />
        <MaterialRevisions revisions={revisions} />
        <FeedbackDisputeSection
          feedbackId={value.feedbackId ?? feedbackId}
          identity={identity}
          canDispute={canDispute}
        />
      </div>
    </section>
  );
}
