import { toast } from "@project2/ui/notifications";
import { useState, type FormEvent } from "react";
import { useFeedbackConclusion } from "../hooks/use-feedback";
import { apiStatusMessage } from "../messages";

/** FB-05: a conclusion records the result, the basis and whether a revision is needed. */
export function FeedbackConclusionForm({
  feedbackId,
  revision,
}: {
  feedbackId: string;
  revision: number;
}) {
  const conclusion = useFeedbackConclusion();
  const [result, setResult] = useState("");
  const [basis, setBasis] = useState("");
  const [needRevision, setNeedRevision] = useState(false);
  const [error, setError] = useState<string>();

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (result.trim() === "") {
      setError("请填写结论结果。");
      return;
    }
    if (basis.trim() === "") {
      setError("请填写结论依据。");
      return;
    }
    setError(undefined);
    try {
      await conclusion.mutateAsync({
        feedbackId,
        body: {
          result: result.trim(),
          basis: basis.trim(),
          needRevision,
          expectedRevision: revision,
        },
      });
      setResult("");
      setBasis("");
      setNeedRevision(false);
      toast.success("已记录结论。");
    } catch (failure) {
      setError(apiStatusMessage(failure, "结论未记录，请重试。"));
    }
  }

  return (
    <form className="form" onSubmit={submit}>
      <label className="field field-wide">
        <span>结论结果</span>
        <textarea
          rows={2}
          maxLength={1000}
          value={result}
          onChange={(event) => setResult(event.target.value)}
        />
      </label>
      <label className="field field-wide">
        <span>结论依据</span>
        <textarea
          rows={3}
          maxLength={2000}
          value={basis}
          onChange={(event) => setBasis(event.target.value)}
        />
      </label>
      <label className="checkbox-field">
        <input
          type="checkbox"
          checked={needRevision}
          onChange={(event) => setNeedRevision(event.target.checked)}
        />
        <span>需要修订</span>
      </label>
      {error ? (
        <p className="notice notice-error" role="alert">
          {error}
        </p>
      ) : null}
      <div className="actions">
        <button type="submit" className="button button-primary" disabled={conclusion.isPending}>
          提交结论
        </button>
      </div>
    </form>
  );
}
