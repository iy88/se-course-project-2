import { publicationFailureReason } from "@project2/ui/publication-failure";
import type { CourseDraftView, CourseReviewRequestView } from "./api";

export const reviewTypeLabels: Record<CourseReviewRequestView["type"], string> = {
  FIRST_PUBLISH: "首次上线",
  UPDATE_PUBLISH: "更新上线",
  REPUBLISH: "重新上线",
  OFFLINE: "下线",
};

const dateTimeFormat = new Intl.DateTimeFormat("zh-CN", {
  dateStyle: "medium",
  timeStyle: "short",
});

export function reviewDateTime(value: string): string {
  const date = new Date(value);
  return Number.isNaN(date.getTime()) ? value : dateTimeFormat.format(date);
}

export function ReviewStatusSummary({
  draft,
  revision,
}: {
  draft: CourseDraftView;
  revision: number;
}) {
  return (
    <dl className="detail">
      {draft.published ? (
        <>
          <div className="detail-row">
            <dt>上线状态</dt>
            <dd>已上线</dd>
          </div>
          <div className="detail-row">
            <dt>上线时间</dt>
            <dd>
              <time dateTime={draft.published.publishedAt}>
                {reviewDateTime(draft.published.publishedAt)}
              </time>
            </dd>
          </div>
        </>
      ) : (
        <div className="detail-row">
          <dt>上线状态</dt>
          <dd>{draft.previouslyPublished ? "已下线" : "尚未上线"}</dd>
        </div>
      )}
      <div className="detail-row">
        <dt>当前草稿版本</dt>
        <dd>{revision}</dd>
      </div>
    </dl>
  );
}

export function PublicationNotice({
  publication,
}: {
  publication: CourseDraftView["publication"];
}) {
  if (!publication) return null;
  if (publication.status === "FAILED") {
    return (
      <p className="notice notice-error" role="alert">
        课程发布失败。{publicationFailureReason(publication.failureCode)}请联系管理员处理。
      </p>
    );
  }
  if (publication.status === "INVALIDATED") {
    return (
      <p className="notice notice-error" role="alert">
        发布候选已失效，请修改草稿后重新送审。{publicationFailureReason(publication.failureCode)}
      </p>
    );
  }
  if (publication.status === "PENDING") {
    return (
      <p className="notice" role="status">
        候选已批准，正在等待发布核验（第 {publication.attempt} 次尝试）。
      </p>
    );
  }
  return (
    <p className="notice notice-error" role="status">
      发布候选已作废，请调整草稿后重新送审。
    </p>
  );
}

export function OpenReviewNotice({
  request,
  busy,
  onWithdraw,
}: {
  request: NonNullable<CourseDraftView["openReviewRequest"]>;
  busy: boolean;
  onWithdraw: (requestId: string) => void;
}) {
  return (
    <div className="notice" role="status">
      <span>
        待审核申请：{reviewTypeLabels[request.type]}，目标版本 {request.targetRevision}，提交于{" "}
        {reviewDateTime(request.submittedAt)}。
      </span>
      <button
        type="button"
        className="link-button"
        disabled={busy}
        onClick={() => onWithdraw(request.requestId)}
      >
        撤回申请
      </button>
    </div>
  );
}

export function PendingOfflineNotice({
  pending,
  busy,
  onWithdraw,
}: {
  pending: NonNullable<CourseDraftView["pendingOfflineRequest"]>;
  busy: boolean;
  onWithdraw: (requestId: string) => void;
}) {
  return (
    <div className="notice" role="status">
      <span>待审核下线申请：提交于 {reviewDateTime(pending.submittedAt)}。</span>
      <button
        type="button"
        className="link-button"
        disabled={busy}
        onClick={() => onWithdraw(pending.requestId)}
      >
        撤回下线申请
      </button>
    </div>
  );
}

export function PrecheckList({
  items,
}: {
  items: NonNullable<CourseReviewRequestView["precheck"]>;
}) {
  const visible = items.filter((item) => !item.code.startsWith("PUBLICATION_"));
  if (visible.length === 0) return null;
  return (
    <ul className="precheck-list">
      {visible.map((item, index) => (
        <li key={`${item.code}-${index}`}>
          <strong>{item.code}</strong>：{item.message}
        </li>
      ))}
    </ul>
  );
}

export function OfflineRequestPanel({
  offlineReason,
  onOfflineReasonChange,
  busy,
  hasPendingOffline,
  hasOpenRequest,
  onSubmit,
}: {
  offlineReason: string;
  onOfflineReasonChange: (value: string) => void;
  busy: string | null;
  hasPendingOffline: boolean;
  hasOpenRequest: boolean;
  onSubmit: () => void;
}) {
  return (
    <section className="offline-panel" aria-labelledby="offline-request-heading">
      <h3 id="offline-request-heading">课程下线</h3>
      <div className="form">
        <label className="field">
          <span>下线原因</span>
          <textarea
            rows={2}
            value={offlineReason}
            onChange={(event) => onOfflineReasonChange(event.target.value)}
            disabled={busy !== null || hasPendingOffline}
          />
        </label>
      </div>
      <div className="actions">
        <button
          type="button"
          className="button button-secondary"
          disabled={busy !== null || hasPendingOffline || hasOpenRequest}
          onClick={onSubmit}
        >
          {busy === "offline" ? "正在提交…" : "提交下线申请"}
        </button>
      </div>
    </section>
  );
}
