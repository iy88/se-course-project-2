import { publicationFailureReason } from "@project2/ui/publication-failure";
import { useMutation, useQueryClient } from "@tanstack/react-query";
import { useState } from "react";
import { protectedQueryKey } from "../../identity";
import type { CourseReviewRequestView, PublicationRetryAccepted } from "./api";
import { courseReviewApi } from "./api";
import { courseReviewErrorMessage } from "./messages";

type Precheck = NonNullable<CourseReviewRequestView["precheck"]>[number];

function publicationMessage(precheck: Precheck, canRetry: boolean) {
  switch (precheck.code) {
    case "PUBLICATION_FAILED":
      return `课程发布失败。${publicationFailureReason(precheck.failureCode)}${canRetry ? "请检查相关服务后重试发布。" : "请刷新页面查看最新状态。"}`;
    case "PUBLICATION_INVALIDATED":
      return `发布候选已失效，需要修改草稿后重新送审。${publicationFailureReason(precheck.failureCode)}`;
    case "PUBLICATION_PENDING":
      return "课程发布正在等待核验，请稍后查看发布状态。";
    case "PUBLICATION_SUPERSEDED":
      return "发布候选已作废，请调整草稿后重新送审。";
    default:
      return null;
  }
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
  precheck: Precheck;
}) {
  const queryClient = useQueryClient();
  const [idempotencyKey] = useState(() => crypto.randomUUID());
  const [accepted, setAccepted] = useState<PublicationRetryAccepted | null>(null);
  const contentId = request.publishedContentId;
  const mutation = useMutation({
    mutationFn: (targetContentId: string) =>
      courseReviewApi.retryPublication(targetContentId, idempotencyKey),
    onSuccess: (result) => {
      setAccepted(result);
      void queryClient.invalidateQueries({
        queryKey: protectedQueryKey("course-review-requests"),
      });
    },
  });
  const canRetry = precheck.code === "PUBLICATION_FAILED" && Boolean(contentId);
  return (
    <section className="review-section" aria-label="发布状态">
      <h3>发布状态</h3>
      <p className={precheck.code === "PUBLICATION_PENDING" ? "notice" : "notice notice-error"}>
        {publicationMessage(precheck, canRetry)}
      </p>
      {canRetry ? (
        <div className="actions">
          <button
            type="button"
            className="button button-primary"
            disabled={mutation.isPending}
            onClick={() => {
              if (contentId) mutation.mutate(contentId);
            }}
          >
            {mutation.isPending ? "正在提交重试…" : "重试发布"}
          </button>
        </div>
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
  const precheck = request.precheck?.find((entry) =>
    [
      "PUBLICATION_FAILED",
      "PUBLICATION_INVALIDATED",
      "PUBLICATION_PENDING",
      "PUBLICATION_SUPERSEDED",
    ].includes(entry.code),
  );
  if (!precheck) return null;
  return <RetryControls request={request} precheck={precheck} />;
}
