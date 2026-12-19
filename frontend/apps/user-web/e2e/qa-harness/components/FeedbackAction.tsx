import { useId, useState } from "react";
import { qaApi, qaErrorMessage } from "../../../src/features/qa/api";
import type { AnswerFeedbackActionProps } from "../../../src/features/qa/component-types";

type Submission = {
  description: string;
  setDescription: (value: string) => void;
  error: string | null;
  submittedId: string | null;
  submitting: boolean;
  submit: () => void;
};

function useFeedbackSubmission(
  targetType: "answer" | "citation",
  targetId: string,
  disabled?: boolean,
  onSubmitted?: (feedbackId: string) => void,
): Submission {
  const [description, setDescription] = useState("");
  const [idempotencyKey] = useState(() => crypto.randomUUID());
  const [submitting, setSubmitting] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [submittedId, setSubmittedId] = useState<string | null>(null);

  async function send() {
    const trimmed = description.trim();
    if (disabled || trimmed.length < 1 || trimmed.length > 2000) {
      setError("请填写 1—2000 字的说明。");
      return;
    }
    setSubmitting(true);
    setError(null);
    try {
      const result = await qaApi.submitAnswerFeedback(
        {
          targetType,
          targetId,
          type: targetType === "answer" ? "answer_error" : "citation_issue",
          description: trimmed,
        },
        idempotencyKey,
      );
      setSubmittedId(result.feedbackId);
      onSubmitted?.(result.feedbackId);
    } catch (failure) {
      setError(qaErrorMessage(failure));
    } finally {
      setSubmitting(false);
    }
  }

  return {
    description,
    setDescription,
    error,
    submittedId,
    submitting,
    submit: () => void send(),
  };
}

function FeedbackForm({
  id,
  submission,
  disabled,
  onCancel,
}: {
  id: string;
  submission: Submission;
  disabled?: boolean;
  onCancel?: () => void;
}) {
  return (
    <section className="qa-feedback-panel" aria-label="反馈内容">
      <label htmlFor={`${id}-description`}>反馈说明</label>
      <textarea
        id={`${id}-description`}
        rows={3}
        value={submission.description}
        disabled={disabled || submission.submitting}
        onChange={(event) => {
          submission.setDescription(event.target.value);
        }}
      />
      {submission.error ? (
        <p className="qa-upload-error" role="alert">
          {submission.error}
        </p>
      ) : null}
      <div className="qa-feedback-actions">
        <button
          type="button"
          className="button button-sm"
          disabled={disabled || submission.submitting}
          onClick={submission.submit}
        >
          {submission.submitting ? "正在提交…" : "提交反馈"}
        </button>
        {onCancel ? (
          <button
            type="button"
            className="button button-secondary button-sm"
            disabled={submission.submitting}
            onClick={onCancel}
          >
            取消
          </button>
        ) : null}
      </div>
    </section>
  );
}

export function DefaultAnswerFeedbackAction({
  targetType,
  targetId,
  disabled,
  onSubmitted,
  onCancel,
}: AnswerFeedbackActionProps) {
  const id = useId();
  const submission = useFeedbackSubmission(targetType, targetId, disabled, onSubmitted);
  if (submission.submittedId) {
    return (
      <div className="qa-feedback-panel" role="status">
        <p>已提交反馈，编号 {submission.submittedId}。</p>
        {onCancel ? (
          <button type="button" className="button button-secondary button-sm" onClick={onCancel}>
            关闭
          </button>
        ) : null}
      </div>
    );
  }
  return (
    <section
      className="qa-feedback-panel"
      aria-label={targetType === "answer" ? "反馈回答" : "反馈引用"}
    >
      <h3>{targetType === "answer" ? "反馈回答" : "反馈引用"}</h3>
      <FeedbackForm id={id} submission={submission} disabled={disabled} onCancel={onCancel} />
    </section>
  );
}
