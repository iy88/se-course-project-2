import { useMutation, useQueryClient } from "@tanstack/react-query";
import { useState } from "react";
import { protectedQueryKey } from "../../identity";
import type { CourseReviewRequestView, PublicationRetryAccepted } from "./api";
import { courseReviewApi } from "./api";
import { courseReviewErrorMessage } from "./messages";

type PublicationPrecheck = "PUBLICATION_FAILED" | "PUBLICATION_PENDING" | "PUBLICATION_SUPERSEDED";

const publicationMessages: Record<PublicationPrecheck, string> = {
  PUBLICATION_FAILED: "课程发布失败，请重试发布",
  PUBLICATION_PENDING: "课程发布正在等待核验，请稍后查看发布状态。",
  PUBLICATION_SUPERSEDED: "发布候选已作废，请调整草稿后重新送审。",
};

function findPublicationPrecheck(
  request: CourseReviewRequestView,
): PublicationPrecheck | undefined {
  const item = request.precheck?.find((entry) =>
    ["PUBLICATION_FAILED", "PUBLICATION_PENDING", "PUBLICATION_SUPERSEDED"].includes(entry.code),
  );
  if (!item) return undefined;
  return item.code as PublicationPrecheck;
}

function RetryResult({ accepted }: { accepted: PublicationRetryAccepted }) {
  return (
    <p className="notice" role="status">
      已受理发布重试：候选 {accepted.candidateId}，发布代 {accepted.publicationEpoch}，第{" "}
      {accepted.attempt} 次尝试。受理不代表已上线，仍需核验成功后切换上线指针。
    </p>
  );
}

function RetryControls({
  request,
  precheck,
}: {
  request: CourseReviewRequestView;
  precheck: PublicationPrecheck;
}) {
  const queryClient = useQueryClient();
  const [idempotencyKey] = useState(() => crypto.randomUUID());
  const [accepted, setAccepted] = useState<PublicationRetryAccepted | null>(null);
  const mutation = useMutation({
    mutationFn: () =>
      courseReviewApi.retryPublication(request.publishedContentId ?? "", idempotencyKey),
    onSuccess: (result) => {
      setAccepted(result);
      void queryClient.invalidateQueries({
        queryKey: protectedQueryKey("course-review-requests"),
      });
    },
  });
  const canRetry = precheck === "PUBLICATION_FAILED" && Boolean(request.publishedContentId);
  return (
    <section className="review-section" aria-label="发布状态">
      <h3>发布状态</h3>
      <p className={precheck === "PUBLICATION_PENDING" ? "notice" : "notice notice-error"}>
        {publicationMessages[precheck]}
      </p>
      {canRetry ? (
        <>
          <p className="muted">
            仅管理员可重试同一有效失败候选；教师端只显示失败状态，不提供重试操作。
          </p>
          <div className="actions">
            <button
              type="button"
              className="button button-primary"
              disabled={mutation.isPending}
              onClick={() => mutation.mutate()}
            >
              {mutation.isPending ? "正在提交重试…" : "重试发布"}
            </button>
          </div>
        </>
      ) : null}
      {mutation.isError ? (
        <p className="notice notice-error" role="alert">
          {courseReviewErrorMessage(mutation.error, "发布重试提交失败，请稍后重试。")}
        </p>
      ) : null}
      {accepted ? <RetryResult accepted={accepted} /> : null}
    </section>
  );
}

export function PublicationStatusSection({ request }: { request: CourseReviewRequestView }) {
  const precheck = findPublicationPrecheck(request);
  if (!precheck) return null;
  return <RetryControls request={request} precheck={precheck} />;
}
