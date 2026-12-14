import { useQuery } from "@tanstack/react-query";
import { LoadingScreen } from "../components/StatusPanel";
import { DecisionForm } from "../features/course-review/DecisionForm";
import { courseReviewApi } from "../features/course-review/api";
import { courseReviewErrorMessage } from "../features/course-review/messages";
import {
  FrozenCandidateSection,
  PreviousSnapshotSection,
  ReviewBackLink,
  ReviewRequestMeta,
  TaxonomyView,
} from "../features/course-review/ReviewDetailSections";
import { protectedQueryKey } from "../identity";

export function CourseReviewDetailPage({
  requestId,
  onBack,
}: {
  requestId: string;
  onBack?: () => void;
}) {
  const detail = useQuery({
    queryKey: protectedQueryKey("course-review-requests", "detail", requestId),
    queryFn: () => courseReviewApi.detail(requestId),
    retry: false,
  });

  if (detail.isPending) {
    return <LoadingScreen label="正在加载审核详情…" />;
  }

  if (detail.isError) {
    return (
      <section className="panel">
        <div className="panel-heading">
          <h2>审核详情</h2>
          <ReviewBackLink onBack={onBack} />
        </div>
        <div className="notice notice-error" role="alert">
          {courseReviewErrorMessage(detail.error, "审核详情加载失败，请重试。")}
          <button type="button" className="link-button" onClick={() => void detail.refetch()}>
            重试
          </button>
        </div>
      </section>
    );
  }

  const value = detail.data;
  const request = value.request;
  return (
    <section className="panel">
      <div className="panel-heading">
        <h2>课程审核详情</h2>
        <ReviewBackLink onBack={onBack} />
      </div>
      <ReviewRequestMeta request={request} />
      <TaxonomyView detail={value} />
      <FrozenCandidateSection candidate={value.candidate} />
      <PreviousSnapshotSection previous={value.previous} />
      <DecisionForm
        key={`${request.requestId}-${request.status}-${request.targetRevision ?? ""}`}
        request={request}
        onDecided={() => undefined}
      />
    </section>
  );
}
