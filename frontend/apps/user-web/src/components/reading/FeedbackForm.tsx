import { ApiError } from "@project2/api-client";
import { useRef, useId, useState, useLayoutEffect, type FormEvent, type ReactNode } from "react";
import { Link } from "@tanstack/react-router";
import { feedbackErrorMessage } from "../../messages";
import {
  submitFeedback,
  type FeedbackSubmitRequest,
  type FeedbackSubmitResult,
} from "../../reading/api";
import type { FeedbackTarget } from "../../reading/types";

const MIN_DESCRIPTION = 1;
const MAX_DESCRIPTION = 2000;

type Props = {
  target: FeedbackTarget;
  title: string;
  onSubmitted?: (feedbackId: string) => void;
  onDismiss: () => void;
};

function requestBody(target: FeedbackTarget, description: string): FeedbackSubmitRequest {
  switch (target.targetType) {
    case "answer":
    case "citation":
      return { ...target, description };
    case "course":
      return {
        targetType: "course",
        type: "course_metadata",
        targetId: target.targetId,
        contentId: target.contentId,
        description,
      };
    case "chapter":
      return {
        targetType: "chapter",
        type: "chapter_metadata",
        targetId: target.targetId,
        contentId: target.contentId,
        courseId: target.courseId,
        description,
      };
    case "material":
      return {
        targetType: "material",
        type: "material_content",
        targetId: target.targetId,
        materialOpenVisitId: target.materialOpenVisitId,
        description,
      };
    default:
      return {
        targetType: "section",
        type: "section_content",
        targetId: target.targetId,
        contentId: target.contentId,
        courseId: target.courseId,
        description,
      };
  }
}

function duplicateFeedbackId(failure: unknown) {
  if (
    !(failure instanceof ApiError) ||
    !["FEEDBACK_ALREADY_SUBMITTED", "FB-4409"].includes(failure.code)
  )
    return;
  const id = failure.details?.existingFeedbackId;
  return typeof id === "string" ? id : undefined;
}

/**
 * Shared FB-01 correction form for course/chapter/section/material targets. The idempotency key is
 * created when the form opens and reused by a retry, so a retried submit returns the same receipt.
 */
export function FeedbackForm({ target, title, onDismiss, onSubmitted }: Props) {
  const titleId = useId();
  const counterId = useId();
  const retry = useRef<{ description: string; key: string } | null>(null);
  const [existing, setExisting] = useState<string>();
  const [description, setDescription] = useState("");
  const [submitting, setSubmitting] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [result, setResult] = useState<FeedbackSubmitResult | null>(null);
  const length = description.trim().length;
  const invalid = length < MIN_DESCRIPTION || length > MAX_DESCRIPTION;

  async function handleSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (invalid) {
      setError("请填写 1—2000 字的说明。");
      return;
    }
    setSubmitting(true);
    setError(null);
    try {
      const text = description.trim();
      if (retry.current?.description !== text)
        retry.current = { description: text, key: crypto.randomUUID() };
      const response = await submitFeedback(requestBody(target, text), retry.current.key);
      setResult(response);
      if (event.target instanceof HTMLFormElement && event.target.isConnected)
        onSubmitted?.(response.feedbackId);
    } catch (failure) {
      const existingId = duplicateFeedbackId(failure);
      if (existingId !== undefined) {
        setExisting(existingId);
        return;
      }
      setError(feedbackErrorMessage(failure));
    } finally {
      setSubmitting(false);
    }
  }

  const panel =
    existing || result ? (
      <FeedbackReceipt
        feedbackId={existing ?? result?.feedbackId ?? ""}
        duplicate={Boolean(existing)}
        title={title}
        onDismiss={onDismiss}
      />
    ) : (
      <section className="feedback-panel" aria-labelledby={titleId}>
        <h3 id={titleId}>{title}</h3>
        <form className="form feedback-form" onSubmit={handleSubmit}>
          {target.targetType === "material" ? (
            <p className="muted">请先打开资料，再提交纠错。</p>
          ) : null}
          <div className="field feedback-field">
            <label htmlFor={`${titleId}-description`}>反馈说明</label>
            <textarea
              id={`${titleId}-description`}
              disabled={submitting}
              value={description}
              rows={5}
              aria-describedby={counterId}
              aria-invalid={length > MAX_DESCRIPTION}
              onChange={(event) => {
                setDescription(event.target.value);
                setError(null);
              }}
            />
            <p id={counterId} className="muted feedback-counter">
              {length}/{MAX_DESCRIPTION} 字
            </p>
          </div>
          {error ? (
            <p className="notice notice-error" role="alert">
              {error}
            </p>
          ) : null}
          <div className="feedback-actions">
            <button type="submit" className="button button-sm" disabled={submitting}>
              {submitting ? "正在提交…" : "提交反馈"}
            </button>
            <button
              type="button"
              className="button button-secondary button-sm"
              onClick={onDismiss}
              disabled={submitting}
            >
              取消
            </button>
          </div>
        </form>
      </section>
    );
  // The QA workspace already owns a dialog for answers and citations.
  if (target.targetType === "answer" || target.targetType === "citation") return panel;
  return (
    <ReadingFeedbackDialog title={title} busy={submitting} onDismiss={onDismiss}>
      {panel}
    </ReadingFeedbackDialog>
  );
}

function ReadingFeedbackDialog({
  title,
  busy,
  onDismiss,
  children,
}: {
  title: string;
  busy: boolean;
  onDismiss: () => void;
  children: ReactNode;
}) {
  const dialog = useRef<HTMLDialogElement>(null);
  useLayoutEffect(() => {
    const element = dialog.current;
    element?.showModal();
    return () => element?.close();
  }, []);
  return (
    <dialog
      ref={dialog}
      className="reading-feedback-dialog"
      aria-label={title}
      onCancel={(event) => {
        event.preventDefault();
        if (!busy) onDismiss();
      }}
    >
      {children}
    </dialog>
  );
}

function FeedbackReceipt({
  feedbackId,
  duplicate,
  title,
  onDismiss,
}: {
  feedbackId: string;
  duplicate: boolean;
  title: string;
  onDismiss: () => void;
}) {
  const titleId = useId();
  return (
    <section className="feedback-panel" aria-labelledby={titleId}>
      <h3 id={titleId}>{title}</h3>
      <p className="feedback-result" role="status">
        {duplicate
          ? "已提交过这条反馈。如对回复有异议，可在原反馈中提出。"
          : `已提交反馈，编号 ${feedbackId}。可在我的反馈中查看。`}
      </p>
      <div className="actions">
        <Link to="/feedback/$feedbackId" params={{ feedbackId }} className="button button-sm">
          {duplicate ? "查看原反馈" : "查看反馈详情"}
        </Link>
        <button type="button" className="button button-secondary button-sm" onClick={onDismiss}>
          关闭
        </button>
      </div>
    </section>
  );
}
