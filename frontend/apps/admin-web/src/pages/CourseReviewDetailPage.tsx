import { useQuery } from "@tanstack/react-query";
import { LoadingScreen } from "../components/StatusPanel";
import { PracticeRevision } from "../features/course-review/ReviewPractices";
import { DecisionForm } from "../features/course-review/DecisionForm";
import { courseReviewApi } from "../features/course-review/api";
import { courseReviewErrorMessage } from "../features/course-review/messages";
import { PublicationStatusSection } from "../features/course-review/PublicationStatusSection";
import {
  AttachedMaterialsSection,
  PreviousSnapshotSection,
  ReviewBackLink,
  ReviewRequestMeta,
  TaxonomyView,
} from "../features/course-review/ReviewDetailSections";
import {
  ReviewCandidateContent,
  ReviewCoverComparison,
  ReviewDiffSummary,
} from "../features/course-review/ReviewDiffSections";
import { computeReviewDiff } from "../features/course-review/courseDiff";
import { protectedQueryKey } from "../identity";

export function CourseReviewDetailPage({
  requestId,
  onBack,
}: {
  requestId: string;
  onBack: () => void;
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
        <div className="back-heading">
          <ReviewBackLink onBack={onBack} />
          <h2>审核详情</h2>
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
  const courseName = value.candidate?.content.name ?? value.previous?.content.name;
  return (
    <section className="panel">
      <div className="back-heading">
        <ReviewBackLink onBack={onBack} />
        <h2>课程审核详情</h2>
      </div>
      <ReviewRequestMeta request={request} courseName={courseName} />
      <PublicationStatusSection request={request} />
      {request.type === "PRACTICE_UPDATE" ? (
        <PracticeRevision detail={value} />
      ) : (
        <>
          <ReviewDiffSummary diff={diff} />
          <ReviewCoverComparison candidate={value.candidate} previous={value.previous} />
          <TaxonomyView detail={value} />
          <AttachedMaterialsSection materials={value.attachedMaterials} />
          <ReviewCandidateContent candidate={value.candidate} diff={diff} />
        </>
      )}
      <PreviousSnapshotSection previous={value.previous} />
      <DecisionForm
        key={`${request.requestId}-${request.status}-${request.targetRevision ?? ""}`}
        request={request}
      />
    </section>
  );
}
