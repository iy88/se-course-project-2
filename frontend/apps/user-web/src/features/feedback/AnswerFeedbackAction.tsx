import { useState } from "react";
import { FeedbackForm } from "../../components/reading/FeedbackForm";
import type { QaTarget } from "../../reading/types";
type Props = {
  targetType: QaTarget["targetType"];
  targetId: string;
  disabled?: boolean;
  onCancel?: () => void;
  onSubmitted?: (feedbackId: string) => void;
};
export function AnswerFeedbackAction(props: Props) {
  return (
    <TargetAction key={`${props.targetType}:${props.targetId}:${props.disabled}`} {...props} />
  );
}
function TargetAction({ targetId, targetType, disabled, onSubmitted, onCancel }: Props) {
  const [open, setOpen] = useState(false);
  const target: QaTarget =
    targetType === "answer"
      ? { targetType, targetId, type: "answer_error" }
      : { targetType, targetId, type: "citation_issue" };
  const title = targetType === "answer" ? "反馈回答错误" : "反馈引用问题";
  return (open || onCancel) && !disabled && targetId ? (
    <FeedbackForm
      title={title}
      target={target}
      onSubmitted={onSubmitted}
      onDismiss={onCancel ?? (() => setOpen(false))}
    />
  ) : (
    <button
      className="link-button"
      type="button"
      disabled={disabled || !targetId}
      onClick={() => setOpen(true)}
    >
      {title}
    </button>
  );
}
