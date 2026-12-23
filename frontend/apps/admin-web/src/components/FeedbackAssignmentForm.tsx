import { AccountPicker } from "@project2/ui/account-picker";
import { toast } from "@project2/ui/notifications";
import { useRef, useState, type FormEvent } from "react";
import { api, type FeedbackAssignmentRequest } from "../api";
import { useAssignmentCandidates, useFeedbackAssignment } from "../hooks/use-feedback";
import { apiStatusMessage, isConflict } from "../messages";

type AssignmentAction = "take_over" | "request_transfer" | "reassign";

const assignmentActions: readonly { value: AssignmentAction; label: string }[] = [
  { value: "take_over", label: "接管" },
  { value: "request_transfer", label: "请求转派" },
  { value: "reassign", label: "重新分派" },
];

function AssignmentReason({
  reason,
  setReason,
}: {
  reason: string;
  setReason: (value: string) => void;
}) {
  return (
    <label className="field field-wide">
      <span>分派原因</span>
      <textarea
        rows={2}
        maxLength={1000}
        value={reason}
        onChange={(event) => setReason(event.target.value)}
      />
    </label>
  );
}

function AssignmentActionSelect({
  value,
  disabled,
  onChange,
}: {
  value: AssignmentAction;
  disabled: boolean;
  onChange: (action: AssignmentAction) => void;
}) {
  return (
    <label className="field">
      <span>分派操作</span>
      <select
        value={value}
        disabled={disabled}
        onChange={(event) => onChange(event.target.value as AssignmentAction)}
      >
        {assignmentActions.map((option) => (
          <option key={option.value} value={option.value}>
            {option.label}
          </option>
        ))}
      </select>
    </label>
  );
}

function AssigneePicker({
  qa,
  candidates,
  value,
  disabled,
  onChange,
}: {
  qa: boolean;
  candidates: ReturnType<typeof useAssignmentCandidates>;
  value: string;
  disabled: boolean;
  onChange: (id: string) => void;
}) {
  const props = { label: "新处理人", value, disabled, onChange };
  if (qa) return <AccountPicker {...props} search={api.adminAccounts.searchAdministrators} />;
  if (candidates.isFetching) return <p role="status">正在查询当前维护人…</p>;
  if (candidates.isError)
    return (
      <div role="alert" className="notice notice-error">
        查询维护人失败。
        <button type="button" className="link-button" onClick={() => void candidates.refetch()}>
          重试
        </button>
      </div>
    );
  if (!candidates.data?.length)
    return (
      <p className="panel-hint" role="status">
        暂无合格维护人，管理员可选择接管。
      </p>
    );
  return <AccountPicker {...props} options={candidates.data} />;
}

/** FB-06: the operator states the action and the reason; a reassignment names the new handler. */
export function FeedbackAssignmentForm({
  feedbackId,
  revision,
  qa,
}: {
  qa: boolean;
  feedbackId: string;
  revision: number;
}) {
  const assignment = useFeedbackAssignment();
  const [action, setAction] = useState<AssignmentAction>("take_over");
  const [reason, setReason] = useState("");
  const [assigneeId, setAssigneeId] = useState("");
  const candidates = useAssignmentCandidates(feedbackId, !qa && action === "reassign");
  const selected =
    qa ||
    (candidates.isSuccess &&
      !candidates.isFetching &&
      candidates.data.some((item) => item.accountId === assigneeId))
      ? assigneeId
      : "";
  const [error, setError] = useState<string>();
  const attempt = useRef<{ signature: string; key: string } | null>(null);

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const trimmed = reason.trim();
    if (trimmed === "") {
      setError("请填写分派原因。");
      return;
    }
    const target = selected;
    if (action === "reassign" && !target) {
      setError("请选择处理人。");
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
      if (action === "reassign" && isConflict(failure)) {
        setAssigneeId("");
        if (!qa) void candidates.refetch();
      }
      setError(apiStatusMessage(failure, "分派未完成，请重试。"));
    }
  }

  return (
    <form className="form" onSubmit={submit}>
      <AssignmentActionSelect
        value={action}
        disabled={assignment.isPending}
        onChange={(next) => {
          setAction(next);
          setAssigneeId("");
          setError(undefined);
        }}
      />
      {action === "reassign" ? (
        <AssigneePicker
          qa={qa}
          candidates={candidates}
          value={selected}
          onChange={setAssigneeId}
          disabled={assignment.isPending}
        />
      ) : null}
      <AssignmentReason reason={reason} setReason={setReason} />
      {error ? (
        <p className="notice notice-error" role="alert">
          {error}
        </p>
      ) : null}
      <div className="actions">
        <button
          type="submit"
          className="button button-primary"
          disabled={assignment.isPending || (action === "reassign" && !selected)}
        >
          提交分派
        </button>
      </div>
    </form>
  );
}
