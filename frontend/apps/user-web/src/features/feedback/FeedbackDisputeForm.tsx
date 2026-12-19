import { useState, type FormEvent } from "react";
import { useFeedbackDispute } from "./hooks";
import type { Identity } from "../../identity";
import { userFeedbackErrorMessage } from "./messages";

export function FeedbackDisputeSection({
  feedbackId,
  identity,
  canDispute,
}: {
  feedbackId: string;
  identity: Identity | null;
  canDispute: boolean;
}) {
  const dispute = useFeedbackDispute(identity);
  const [reason, setReason] = useState("");
  const [error, setError] = useState<string>();
  const [status, setStatus] = useState<string>();

  async function submitDispute() {
    const trimmed = reason.trim();
    if (trimmed === "") {
      setError("请填写异议说明。");
      return;
    }
    if (trimmed.length > 1000) {
      setError("异议说明不能超过 1000 个字。");
      return;
    }
    setError(undefined);
    setStatus(undefined);
    try {
      await dispute.mutateAsync({
        feedbackId,
        body: { reason: trimmed },
        idempotencyKey: crypto.randomUUID(),
      });
      setReason("");
      setStatus("已提交异议。");
    } catch (failure) {
      setError(userFeedbackErrorMessage(failure, "异议提交失败，请重试。"));
    }
  }

  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    void submitDispute();
  }

  if (!canDispute) {
    if (status) {
      return (
        <p className="notice" role="status">
          {status}
        </p>
      );
    }
    return error ? (
      <p className="notice notice-error" role="alert">
        {error}
      </p>
    ) : null;
  }

  return (
    <section className="feedback-section">
      <h3>提出异议</h3>
      <form className="form" onSubmit={submit}>
        <label className="field field-wide">
          <span>异议说明（最多 1000 字）</span>
          <textarea
            rows={3}
            maxLength={1000}
            value={reason}
            onChange={(event) => setReason(event.target.value)}
            disabled={dispute.isPending}
          />
        </label>
        {error ? (
          <p className="notice notice-error" role="alert">
            {error}
          </p>
        ) : null}
        {status ? (
          <p className="notice" role="status">
            {status}
          </p>
        ) : null}
        <div className="actions">
          <button type="submit" className="button" disabled={dispute.isPending}>
            {dispute.isPending ? "正在提交…" : "提交异议"}
          </button>
        </div>
      </form>
    </section>
  );
}
