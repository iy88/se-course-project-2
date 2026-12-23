import { NavigationIcon } from "@project2/ui/shell";
import { useMutation, useQueryClient } from "@tanstack/react-query";
import { toast } from "@project2/ui/notifications";
import { Link } from "@tanstack/react-router";
import { useState } from "react";
import type { Identity } from "../../identity";
import { userFeedbackApi, type HandlingAction, type FeedbackDetail } from "./api";
import { feedbackKey } from "./hooks";
import { userFeedbackErrorMessage } from "./messages";

function ConclusionForm({
  busy,
  submit,
}: {
  busy: boolean;
  submit: (command: HandlingAction) => void;
}) {
  const [result, setResult] = useState("");
  const [basis, setBasis] = useState("");
  const [needRevision, setNeedRevision] = useState(false);
  return (
    <form
      className="form"
      onSubmit={(event) => {
        event.preventDefault();
        if (result.trim() && basis.trim() && !busy)
          submit({
            action: "conclude",
            result: result.trim(),
            basis: basis.trim(),
            needRevision,
          });
      }}
    >
      <label className="field field-wide">
        处理结论
        <textarea
          required
          maxLength={2000}
          value={result}
          onChange={(event) => setResult(event.target.value)}
        />
      </label>
      <label className="field field-wide">
        处理依据
        <textarea
          required
          maxLength={2000}
          value={basis}
          onChange={(event) => setBasis(event.target.value)}
        />
      </label>
      <label>
        <input
          type="checkbox"
          checked={needRevision}
          onChange={(event) => setNeedRevision(event.target.checked)}
        />
        需要修订
      </label>
      <div className="actions">
        <button
          className="button button-primary"
          type="submit"
          disabled={busy || !result.trim() || !basis.trim()}
        >
          提交结论
        </button>
      </div>
    </form>
  );
}

export function TeacherFeedbackActions({
  detail,
  identity,
}: {
  detail: FeedbackDetail;
  identity: Identity;
}) {
  const client = useQueryClient();
  const [reason, setReason] = useState("");

  const requested = "pendingTransferRequest" in detail && detail.pendingTransferRequest;
  const handling = useMutation({
    mutationFn: (command: HandlingAction) =>
      userFeedbackApi.handle(detail.feedbackId, detail.revision, command),
    onSuccess: (_, command) => {
      toast.success(
        command.action === "accept"
          ? "已受理反馈。"
          : command.action === "conclude"
            ? "处理结论已提交。"
            : "转派申请已提交。",
      );
    },
    onSettled: () => client.invalidateQueries({ queryKey: feedbackKey(identity) }),
  });
  const busy = handling.isPending;
  const active = detail.stage === "pending" || detail.stage === "in_progress";
  return (
    <section className="feedback-section">
      <div className="back-heading">
        <Link
          to="/teacher/feedback"
          className="back-link"
          aria-label="返回反馈处理列表"
          title="返回反馈处理列表"
        >
          <NavigationIcon name="back" />
        </Link>
        <h2>处理反馈</h2>
      </div>
      {handling.isError && (
        <p role="alert" className="notice notice-error">
          {userFeedbackErrorMessage(handling.error)}
        </p>
      )}
      {detail.stage === "pending" && (
        <button
          className="button button-primary"
          type="button"
          disabled={busy}
          onClick={() => handling.mutate({ action: "accept" })}
        >
          受理反馈
        </button>
      )}
      {detail.stage === "in_progress" && <ConclusionForm busy={busy} submit={handling.mutate} />}
      {active &&
        (requested ? (
          <p role="status">等待管理员转派。</p>
        ) : (
          <details className="feedback-metadata">
            <summary>申请转派</summary>
            <form
              className="form"
              onSubmit={(event) => {
                event.preventDefault();
                if (reason.trim() && !busy)
                  handling.mutate({ action: "request_transfer", reason: reason.trim() });
              }}
            >
              <label className="field field-wide">
                转派原因
                <textarea
                  required
                  maxLength={1000}
                  value={reason}
                  onChange={(event) => setReason(event.target.value)}
                />
              </label>
              <div className="actions">
                <button
                  type="submit"
                  className="button button-secondary"
                  disabled={busy || !reason.trim()}
                >
                  提交转派申请
                </button>
              </div>
            </form>
          </details>
        ))}
    </section>
  );
}
