import { useQuery } from "@tanstack/react-query";
import { LoadingScreen } from "../components/StatusPanel";
import { DecisionForm } from "../features/course-review/DecisionForm";
import { courseReviewApi } from "../features/course-review/api";
import { courseReviewErrorMessage } from "../features/course-review/messages";
import { PublicationStatusSection } from "../features/course-review/PublicationStatusSection";
import {
  PreviousSnapshotSection,
  ReviewBackLink,
  ReviewRequestMeta,
  TaxonomyView,
} from "../features/course-review/ReviewDetailSections";
import {
  ReviewCandidateContent,
  ReviewDiffSummary,
} from "../features/course-review/ReviewDiffSections";
import { computeReviewDiff } from "../features/course-review/courseDiff";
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
  const diff = computeReviewDiff(value);
  const courseName =
    value.candidate?.content.name ?? value.previous?.content.name ?? "课程名称不可用";
  return (
    <section className="panel">
      <div className="panel-heading">
        <h2>课程审核详情</h2>
        <ReviewBackLink onBack={onBack} />
      </div>
      <ReviewRequestMeta request={request} courseName={courseName} />
      <PublicationStatusSection request={request} />
      <ReviewDiffSummary diff={diff} />
      <TaxonomyView detail={value} />
      <ReviewCandidateContent candidate={value.candidate} diff={diff} />
      <PreviousSnapshotSection previous={value.previous} />
      <DecisionForm
        key={`${request.requestId}-${request.status}-${request.targetRevision ?? ""}`}
        request={request}
        onDecided={() => undefined}
      />
    </section>
  );
}
