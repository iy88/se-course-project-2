import { toast } from "@project2/ui/notifications";
import { useRef, useState, type FormEvent } from "react";
import type { FeedbackAssignmentRequest } from "../api";
import { useFeedbackAssignment } from "../hooks/use-feedback";
import { apiStatusMessage } from "../messages";

type AssignmentAction = "take_over" | "request_transfer" | "reassign";

const assignmentActions: readonly { value: AssignmentAction; label: string }[] = [
  { value: "take_over", label: "接管" },
  { value: "request_transfer", label: "请求转派" },
  { value: "reassign", label: "重新分派" },
];

const uuidPattern = /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/iu;

/** FB-06: the operator states the action and the reason; a reassignment names the new handler. */
export function FeedbackAssignmentForm({
  feedbackId,
  revision,
}: {
  feedbackId: string;
  revision: number;
}) {
  const assignment = useFeedbackAssignment();
  const [action, setAction] = useState<AssignmentAction>("take_over");
  const [reason, setReason] = useState("");
  const [assigneeId, setAssigneeId] = useState("");
  const [error, setError] = useState<string>();
  const attempt = useRef<{ signature: string; key: string } | null>(null);

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const trimmed = reason.trim();
    if (trimmed === "") {
      setError("请填写分派原因。");
      return;
    }
    const target = assigneeId.trim();
    if (action === "reassign" && !uuidPattern.test(target)) {
      setError("请填写有效的处理人账号 ID。");
      return;
    }
    setError(undefined);
    const body: FeedbackAssignmentRequest =
      action === "reassign"
        ? { action, reason: trimmed, expectedRevision: revision, assigneeId: target }
        : { action, reason: trimmed, expectedRevision: revision };
    const signature = JSON.stringify(body);
    if (!attempt.current || attempt.current.signature !== signature) {
      attempt.current = { signature, key: crypto.randomUUID() };
    }
    try {
      await assignment.mutateAsync({ feedbackId, body, idempotencyKey: attempt.current.key });
      attempt.current = null;
      setReason("");
      setAssigneeId("");
      toast.success("已更新处理人。");
    } catch (failure) {
      setError(apiStatusMessage(failure, "分派未完成，请重试。"));
    }
  }

  return (
    <form className="form" onSubmit={submit}>
      <label className="field">
        <span>分派操作</span>
        <select
          value={action}
          onChange={(event) => setAction(event.target.value as AssignmentAction)}
        >
          {assignmentActions.map((option) => (
            <option key={option.value} value={option.value}>
              {option.label}
            </option>
          ))}
        </select>
      </label>
      {action === "reassign" ? (
        <label className="field">
          <span>处理人账号 ID</span>
          <input value={assigneeId} onChange={(event) => setAssigneeId(event.target.value)} />
        </label>
      ) : null}
      <label className="field field-wide">
        <span>分派原因</span>
        <textarea
          rows={2}
          maxLength={1000}
          value={reason}
          onChange={(event) => setReason(event.target.value)}
        />
      </label>
      {error ? (
        <p className="notice notice-error" role="alert">
          {error}
        </p>
      ) : null}
      <div className="actions">
        <button type="submit" className="button button-primary" disabled={assignment.isPending}>
          提交分派
        </button>
      </div>
    </form>
  );
}
