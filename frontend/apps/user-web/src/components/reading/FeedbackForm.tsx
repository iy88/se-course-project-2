import { useId, useState, type FormEvent } from "react";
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
  onDismiss: () => void;
};

function requestBody(target: FeedbackTarget, description: string): FeedbackSubmitRequest {
  switch (target.targetType) {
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

/**
 * Shared FB-01 correction form for course/chapter/section/material targets. The idempotency key is
 * created when the form opens and reused by a retry, so a retried submit returns the same receipt.
 */
export function FeedbackForm({ target, title, onDismiss }: Props) {
  const titleId = useId();
  const counterId = useId();
  const [idempotencyKey] = useState(() => crypto.randomUUID());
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
      setResult(await submitFeedback(requestBody(target, description.trim()), idempotencyKey));
    } catch (failure) {
      setError(feedbackErrorMessage(failure));
    } finally {
      setSubmitting(false);
    }
  }

  if (result) {
    return (
      <section className="feedback-panel" aria-labelledby={titleId}>
        <h3 id={titleId}>{title}</h3>
        <p className="feedback-result" role="status">
          已提交，反馈编号 {result.feedbackId}。可在我的反馈中查看。
        </p>
        <div className="actions">
          <Link
            to="/feedback/$feedbackId"
            params={{ feedbackId: result.feedbackId }}
            className="button button-sm"
          >
            查看反馈详情
          </Link>
          <button type="button" className="button button-secondary button-sm" onClick={onDismiss}>
            关闭
          </button>
        </div>
      </section>
    );
  }

  return (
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
}
