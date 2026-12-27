import { useState } from "react";
import {
  courseAuthoringApi,
  type CourseDraftView,
  type CourseReviewSubmission,
  type CourseReviewRequestView,
} from "./api";
import { DraftMaterialsPanel, draftMaterialSubmitState } from "./DraftMaterialsPanel";
import { courseErrorMessage, isConflict } from "./messages";
import {
  OfflineRequestPanel,
  OpenReviewNotice,
  PendingOfflineNotice,
  PrecheckList,
  PublicationNotice,
  ReviewStatusSummary,
} from "./ReviewPanelSections";

function submissionType(draft: CourseDraftView): CourseReviewSubmission["type"] {
  if (draft.published) return "UPDATE_PUBLISH";
  return draft.previouslyPublished ? "REPUBLISH" : "FIRST_PUBLISH";
}

const reviewLabels = {
  FIRST_PUBLISH: "提交首次上线审核",
  REPUBLISH: "提交重新上线审核",
  PRACTICE_UPDATE: "仅提交练习审核",
  UPDATE_PUBLISH: "提交更新审核",
};

function ReviewSubmitSection({
  note,
  onNoteChange,
  busy,
  hasOpenRequest,
  hasPendingOffline,
  type,
  joint,
  blockedReason,
  onPractice,
  onSubmit,
}: {
  note: string;
  onNoteChange: (value: string) => void;
  busy: string | null;
  hasOpenRequest: boolean;
  hasPendingOffline: boolean;
  type: CourseReviewSubmission["type"];
  joint: boolean;
  blockedReason: string | null;
  onPractice: () => void;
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
          disabled={busy !== null || hasOpenRequest || hasPendingOffline || blockedReason !== null}
          onClick={onSubmit}
        >
          {busy === "review" ? "正在提交…" : joint ? "提交联合审核" : reviewLabels[type]}
        </button>
        {type === "UPDATE_PUBLISH" && (
          <button
            type="button"
            className="button button-secondary"
            disabled={busy !== null || hasOpenRequest || hasPendingOffline}
            onClick={onPractice}
          >
            仅提交练习审核
          </button>
        )}
      </div>
    </>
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

  async function submitReview(practiceOnly = false) {
    if (busy) return;
    if (note.trim().length > 500) {
      setError("送审说明不能超过 500 个字。");
      return;
    }
    const type = practiceOnly ? "PRACTICE_UPDATE" : submissionType(draft);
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
      await courseAuthoringApi.withdrawReview(requestId);
      setStatus("申请已撤回。");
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
  const { blockedReason, joint } = draftMaterialSubmitState(draft);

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

      <DraftMaterialsPanel draft={draft} mode="review" onRefresh={onRefresh} />

      <ReviewSubmitSection
        note={actions.note}
        onNoteChange={actions.setNote}
        busy={actions.busy}
        hasOpenRequest={hasOpenRequest}
        hasPendingOffline={hasPendingOffline}
        type={submissionType(draft)}
        joint={joint}
        blockedReason={blockedReason}
        onPractice={() => void actions.submitReview(true)}
        onSubmit={() => void actions.submitReview()}
      />

      {blockedReason ? (
        <p className="notice notice-error" role="status">
          {blockedReason}
        </p>
      ) : null}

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
