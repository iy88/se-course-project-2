import { publicationFailureReason } from "@project2/ui/publication-failure";
import { useState } from "react";
import {
  courseAuthoringApi,
  type CourseDraftView,
  type CourseReviewSubmission,
  type CourseReviewRequestView,
} from "./api";
import { courseErrorMessage, isConflict } from "./messages";

const reviewTypeLabels: Record<CourseReviewRequestView["type"], string> = {
  FIRST_PUBLISH: "首次上线",
  UPDATE_PUBLISH: "更新上线",
  REPUBLISH: "重新上线",
  OFFLINE: "下线",
};

const reviewStatusLabels: Record<CourseReviewRequestView["status"], string> = {
  OPEN: "待审核",
  APPROVED: "已通过",
  REJECTED: "已驳回",
  WITHDRAWN: "已撤回",
};

const dateTimeFormat = new Intl.DateTimeFormat("zh-CN", {
  dateStyle: "medium",
  timeStyle: "short",
});

function formatDateTime(value: string): string {
  const date = new Date(value);
  return Number.isNaN(date.getTime()) ? value : dateTimeFormat.format(date);
}

function ReviewStatusSummary({ draft, revision }: { draft: CourseDraftView; revision: number }) {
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
                {formatDateTime(draft.published.publishedAt)}
              </time>
            </dd>
          </div>
        </>
      ) : (
        <div className="detail-row">
          <dt>上线状态</dt>
          <dd>尚未上线</dd>
        </div>
      )}
      <div className="detail-row">
        <dt>当前草稿版本</dt>
        <dd>{revision}</dd>
      </div>
    </dl>
  );
}

function PublicationNotice({ publication }: { publication: CourseDraftView["publication"] }) {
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

function OpenReviewNotice({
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
        {request.submittedAt}。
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

function PendingOfflineNotice({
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
      <span>待审核下线申请：提交于 {pending.submittedAt}。</span>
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

function ReviewSubmitSection({
  note,
  onNoteChange,
  busy,
  hasOpenRequest,
  hasPendingOffline,
  published,
  onSubmit,
}: {
  note: string;
  onNoteChange: (value: string) => void;
  busy: string | null;
  hasOpenRequest: boolean;
  hasPendingOffline: boolean;
  published: boolean;
  onSubmit: () => void;
}) {
  return (
    <>
      <div className="form">
        <label className="field">
          <span>送审说明（可选，最多 500 字）</span>
          <textarea
            rows={3}
            value={note}
            onChange={(event) => onNoteChange(event.target.value)}
            disabled={busy !== null || hasOpenRequest}
          />
        </label>
      </div>
      <div className="actions">
        <button
          type="button"
          className="button"
          disabled={busy !== null || hasOpenRequest || hasPendingOffline}
          onClick={onSubmit}
        >
          {busy === "review" ? "正在提交…" : published ? "提交更新审核" : "提交首次上线审核"}
        </button>
      </div>
    </>
  );
}

function PrecheckList({ items }: { items: NonNullable<CourseReviewRequestView["precheck"]> }) {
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

function OfflineRequestPanel({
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

function useReviewPanelActions(
  courseId: string,
  draft: CourseDraftView,
  revision: number,
  onRefresh: () => Promise<unknown>,
) {
  const [note, setNote] = useState("");
  const [offlineReason, setOfflineReason] = useState("");
  const [busy, setBusy] = useState<string | null>(null);
  const [error, setError] = useState("");
  const [status, setStatus] = useState("");
  const [precheck, setPrecheck] = useState<CourseReviewRequestView["precheck"]>(undefined);

  async function runAction(key: string, action: () => Promise<void>) {
    setBusy(key);
    setError("");
    setStatus("");
    try {
      await action();
    } catch (failure) {
      setError(courseErrorMessage(failure));
      if (isConflict(failure)) await onRefresh();
    } finally {
      setBusy(null);
    }
  }

  async function submitReview() {
    if (busy) return;
    if (note.trim().length > 500) {
      setError("送审说明不能超过 500 个字。");
      return;
    }
    const type: CourseReviewSubmission["type"] = draft.published
      ? "UPDATE_PUBLISH"
      : "FIRST_PUBLISH";
    await runAction("review", async () => {
      const result = await courseAuthoringApi.submitReview(courseId, {
        type,
        draftRevision: revision,
        ...(note.trim() === "" ? {} : { note: note.trim() }),
      });
      setPrecheck(result.precheck);
      setNote("");
      setStatus("审核申请已提交。");
      await onRefresh();
    });
  }

  async function withdraw(requestId: string) {
    if (busy) return;
    await runAction(`withdraw-${requestId}`, async () => {
      const result = await courseAuthoringApi.withdrawReview(requestId);
      setStatus(`申请已撤回（${reviewStatusLabels[result.status]}）。`);
      await onRefresh();
    });
  }

  async function submitOffline() {
    if (busy) return;
    if (offlineReason.trim() === "") {
      setError("请填写下线原因。");
      return;
    }
    await runAction("offline", async () => {
      await courseAuthoringApi.submitOffline(courseId, { reason: offlineReason.trim() });
      setOfflineReason("");
      setStatus("下线申请已提交。");
      await onRefresh();
    });
  }

  return {
    note,
    setNote,
    offlineReason,
    setOfflineReason,
    busy,
    error,
    status,
    precheck,
    submitReview,
    withdraw,
    submitOffline,
  };
}

export function ReviewPanel({
  courseId,
  draft,
  revision,
  onRefresh,
}: {
  courseId: string;
  draft: CourseDraftView;
  revision: number;
  onRefresh: () => Promise<unknown>;
}) {
  const actions = useReviewPanelActions(courseId, draft, revision, onRefresh);
  const hasOpenRequest = draft.openReviewRequest !== null;
  const hasPendingOffline = draft.pendingOfflineRequest !== null;

  return (
    <section className="panel" aria-labelledby="draft-review-heading">
      <h2 id="draft-review-heading">审核与发布</h2>
      <ReviewStatusSummary draft={draft} revision={revision} />
      <PublicationNotice publication={draft.publication} />

      {draft.openReviewRequest ? (
        <OpenReviewNotice
          request={draft.openReviewRequest}
          busy={actions.busy !== null}
          onWithdraw={(requestId) => void actions.withdraw(requestId)}
        />
      ) : null}

      {draft.pendingOfflineRequest ? (
        <PendingOfflineNotice
          pending={draft.pendingOfflineRequest}
          busy={actions.busy !== null}
          onWithdraw={(requestId) => void actions.withdraw(requestId)}
        />
      ) : null}

      <ReviewSubmitSection
        note={actions.note}
        onNoteChange={actions.setNote}
        busy={actions.busy}
        hasOpenRequest={hasOpenRequest}
        hasPendingOffline={hasPendingOffline}
        published={Boolean(draft.published)}
        onSubmit={() => void actions.submitReview()}
      />

      {actions.precheck && actions.precheck.length > 0 ? (
        <PrecheckList items={actions.precheck} />
      ) : null}

      {draft.published ? (
        <OfflineRequestPanel
          offlineReason={actions.offlineReason}
          onOfflineReasonChange={actions.setOfflineReason}
          busy={actions.busy}
          hasPendingOffline={hasPendingOffline}
          hasOpenRequest={hasOpenRequest}
          onSubmit={() => void actions.submitOffline()}
        />
      ) : null}

      {actions.error ? (
        <p className="notice notice-error" role="alert">
          {actions.error}
        </p>
      ) : null}
      {actions.status ? (
        <p className="notice" role="status">
          {actions.status}
        </p>
      ) : null}
    </section>
  );
}
