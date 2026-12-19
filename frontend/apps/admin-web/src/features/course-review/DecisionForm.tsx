import { useMutation, useQueryClient } from "@tanstack/react-query";
import { toast } from "@project2/ui/notifications";
import { Link } from "@tanstack/react-router";
import { useState, type FormEvent } from "react";
import type { CourseReviewDecision, CourseReviewRequestView } from "./api";
import { courseReviewApi } from "./api";
import { reviewStatusLabels } from "./labels";
import { courseReviewErrorMessage, isCourseReviewConflict } from "./messages";
import { protectedQueryKey } from "../../identity";

type DecisionKind = "APPROVE" | "REJECT";

type DecisionInput = {
  decision: DecisionKind;
  request: CourseReviewRequestView;
  reason: string;
  requireModification: boolean;
  modificationRequirement: string;
};

function rejectValidationError(
  reason: string,
  requireModification: boolean,
  modificationRequirement: string,
): string | undefined {
  if (reason.trim() === "") return "驳回时必须填写驳回理由。";
  if (reason.trim().length > 1000) return "驳回理由不能超过 1000 个字。";
  if (requireModification && modificationRequirement.trim() === "") {
    return "已标记要求修改，请填写修改要求。";
  }
  if (modificationRequirement.trim().length > 2000) return "修改要求不能超过 2000 个字。";
  return undefined;
}

function buildDecisionBody(input: DecisionInput): {
  body?: CourseReviewDecision;
  error?: string;
} {
  const { targetRevision } = input.request;
  if (input.decision === "APPROVE" && input.request.type !== "OFFLINE" && targetRevision == null) {
    return { error: "送审版本缺失，请重新打开审核详情。" };
  }
  const target = targetRevision == null ? {} : { targetRevision };
  if (input.decision === "REJECT") {
    const error = rejectValidationError(
      input.reason,
      input.requireModification,
      input.modificationRequirement,
    );
    if (error) return { error };
    return {
      body: {
        decision: input.decision,
        ...target,
        reason: input.reason.trim(),
        requireModification: input.requireModification,
        ...(input.requireModification
          ? { modificationRequirement: input.modificationRequirement.trim() }
          : {}),
      },
    };
  }
  return { body: { decision: input.decision, ...target } };
}

function DecisionResult({ submitted }: { submitted: CourseReviewRequestView }) {
  const maintenanceItemId = submitted.maintenanceItemId;
  return (
    <section className="review-section" aria-label="审核结果">
      <h3>审核结果</h3>
      <p className="notice notice-info" role="status">
        申请状态：{reviewStatusLabels[submitted.status]}
        {maintenanceItemId ? `，已创建维护待办 ${maintenanceItemId}` : ""}
        {maintenanceItemId ? (
          <>
            {" "}
            <Link
              to="/maintenance/$itemId"
              params={{ itemId: maintenanceItemId }}
              className="link-button"
            >
              查看维护事项
            </Link>
          </>
        ) : null}
      </p>
    </section>
  );
}

function DecisionClosed({ status }: { status: CourseReviewRequestView["status"] }) {
  return (
    <section className="review-section" aria-label="审核决定">
      <h3>审核决定</h3>
      <p className="panel-hint">该申请已结束（{reviewStatusLabels[status]}），不能再次决定。</p>
    </section>
  );
}

function PrecheckList({ items }: { items: NonNullable<CourseReviewRequestView["precheck"]> }) {
  const visible = items.filter((item) => !item.code.startsWith("PUBLICATION_"));
  if (visible.length === 0) return null;
  return (
    <ul className="review-precheck">
      {visible.map((item, index) => (
        <li key={`${item.code}-${index}`}>
          <strong>{item.code}</strong>：{item.message}
        </li>
      ))}
    </ul>
  );
}

type DecisionFieldsProps = {
  decision: DecisionKind;
  setDecision: (value: DecisionKind) => void;
  reason: string;
  setReason: (value: string) => void;
  requireModification: boolean;
  setRequireModification: (value: boolean) => void;
  modificationRequirement: string;
  setModificationRequirement: (value: string) => void;
  pending: boolean;
  error: string;
  onSubmit: (event: FormEvent<HTMLFormElement>) => void;
};

function DecisionFields(props: DecisionFieldsProps) {
  const {
    decision,
    setDecision,
    reason,
    setReason,
    requireModification,
    setRequireModification,
    modificationRequirement,
    setModificationRequirement,
    pending,
    error,
    onSubmit,
  } = props;
  return (
    <form className="form" onSubmit={onSubmit}>
      <label className="field">
        <span>审核决定</span>
        <select
          value={decision}
          onChange={(event) => setDecision(event.target.value as DecisionKind)}
          disabled={pending}
        >
          <option value="APPROVE">通过</option>
          <option value="REJECT">驳回</option>
        </select>
      </label>
      {decision === "REJECT" ? (
        <>
          <label className="field field-wide">
            <span>驳回理由（必填，最多 1000 字）</span>
            <textarea
              rows={3}
              value={reason}
              onChange={(event) => setReason(event.target.value)}
              disabled={pending}
            />
          </label>
          <label className="check-row">
            <input
              type="checkbox"
              checked={requireModification}
              onChange={(event) => setRequireModification(event.target.checked)}
              disabled={pending}
            />
            <span>要求修改并创建维护待办</span>
          </label>
          {requireModification ? (
            <label className="field field-wide">
              <span>修改要求（必填，最多 2000 字）</span>
              <textarea
                rows={3}
                value={modificationRequirement}
                onChange={(event) => setModificationRequirement(event.target.value)}
                disabled={pending}
              />
            </label>
          ) : null}
        </>
      ) : null}
      {error ? (
        <p className="notice notice-error" role="alert">
          {error}
        </p>
      ) : null}
      <div className="actions">
        <button
          type="submit"
          className={decision === "APPROVE" ? "button button-primary" : "button button-danger"}
          disabled={pending}
        >
          {pending ? "正在提交…" : decision === "APPROVE" ? "通过申请" : "驳回申请"}
        </button>
      </div>
    </form>
  );
}

export function DecisionForm({ request }: { request: CourseReviewRequestView }) {
  const queryClient = useQueryClient();
  const [decision, setDecision] = useState<DecisionKind>("APPROVE");
  const [reason, setReason] = useState("");
  const [requireModification, setRequireModification] = useState(false);
  const [modificationRequirement, setModificationRequirement] = useState("");
  const [error, setError] = useState("");
  const [submitted, setSubmitted] = useState<CourseReviewRequestView | null>(null);

  const mutation = useMutation({
    mutationFn: (body: CourseReviewDecision) => courseReviewApi.decide(request.requestId, body),
    onSuccess: (result) => {
      setSubmitted(result);
      setError("");
      toast.success(result.status === "APPROVED" ? "已通过课程审核申请。" : "已驳回课程审核申请。");
      void queryClient.invalidateQueries({
        queryKey: protectedQueryKey("course-review-requests"),
      });
    },
    onError: (failure) => {
      setError(courseReviewErrorMessage(failure, "审核决定提交失败，请重试。"));
      if (isCourseReviewConflict(failure)) {
        void queryClient.invalidateQueries({
          queryKey: protectedQueryKey("course-review-requests"),
        });
      }
    },
  });

  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (mutation.isPending) return;
    const result = buildDecisionBody({
      decision,
      request,
      reason,
      requireModification,
      modificationRequirement,
    });
    if (result.error) {
      setError(result.error);
      return;
    }
    setError("");
    if (result.body) mutation.mutate(result.body);
  }

  if (submitted) return <DecisionResult submitted={submitted} />;
  if (request.status !== "OPEN") return <DecisionClosed status={request.status} />;

  return (
    <section className="review-section" aria-label="审核决定">
      <h3>审核决定</h3>
      {request.precheck && request.precheck.length > 0 ? (
        <PrecheckList items={request.precheck} />
      ) : null}
      <DecisionFields
        decision={decision}
        setDecision={setDecision}
        reason={reason}
        setReason={setReason}
        requireModification={requireModification}
        setRequireModification={setRequireModification}
        modificationRequirement={modificationRequirement}
        setModificationRequirement={setModificationRequirement}
        pending={mutation.isPending}
        error={error}
        onSubmit={submit}
      />
    </section>
  );
}
