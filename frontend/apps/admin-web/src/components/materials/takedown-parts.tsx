import { useState } from "react";
import { useQueryClient } from "@tanstack/react-query";
import { useAction } from "@project2/account-ui";
import type { MaterialOpenTakedown, MaterialTakedownImpact } from "@project2/api-client/material";
import { api } from "../../api";
import { materialKeys } from "../../hooks/use-materials";
import { formatDateTime } from "../../labels";
import { shortId, takedownStatusLabels } from "../../material-labels";
import { materialAction } from "./material-action";
import { useTakedownImpact } from "./use-takedown";

type TakedownState = ReturnType<typeof useTakedownImpact>;

export function ImpactFacts({ impact }: { impact: MaterialTakedownImpact }) {
  return (
    <dl className="detail">
      <div className="detail-row">
        <dt>目标版本</dt>
        <dd>
          第 {impact.targetVersionNo} 版（{shortId(impact.targetVersionId)}）
        </dd>
      </div>
      <div className="detail-row">
        <dt>已上线课程</dt>
        <dd>
          {impact.publishedCourses.length === 0
            ? "无"
            : impact.publishedCourses
                .map((course) => `${course.courseName}（${course.bindings.length} 处绑定）`)
                .join("、")}
        </dd>
      </div>
      <div className="detail-row">
        <dt>仅草稿课程</dt>
        <dd>
          {impact.draftOnlyCourses.length === 0
            ? "无"
            : impact.draftOnlyCourses
                .map((course) => `${course.courseName}（草稿修订 ${course.draftRevision}）`)
                .join("、")}
        </dd>
      </div>
      <div className="detail-row">
        <dt>计算时间</dt>
        <dd>{formatDateTime(impact.computedAt)}</dd>
      </div>
    </dl>
  );
}

export function TakedownCreatePanel({
  materialId,
  onCreated,
}: {
  materialId: string;
  onCreated: (impact: MaterialTakedownImpact) => void;
}) {
  const client = useQueryClient();
  const action = useAction();
  const [reason, setReason] = useState("");

  function createRequest() {
    void action.run(() =>
      materialAction(async () => {
        if (reason.trim() === "") throw new Error("请填写撤下原因。");
        const accepted = await api.materials.requestMaterialTakedown(materialId, {
          reason: reason.trim(),
        });
        onCreated(accepted.impact);
        await client.invalidateQueries({ queryKey: materialKeys.all });
        return "已提交撤下申请，请确认影响范围。";
      }),
    );
  }

  return (
    <>
      <label className="field">
        <span>撤下原因</span>
        <textarea rows={3} value={reason} onChange={(event) => setReason(event.target.value)} />
      </label>
      <div className="actions">
        <button
          type="button"
          className="button button-danger"
          disabled={action.busy}
          onClick={createRequest}
        >
          发起撤下申请
        </button>
      </div>
    </>
  );
}

export function TakedownSummary({
  request,
  state,
}: {
  request: MaterialOpenTakedown;
  state: TakedownState;
}) {
  const action = useAction();

  function readImpact() {
    void action.run(() =>
      state.run(async () => {
        await state.refresh();
      }),
    );
  }

  return (
    <>
      <dl className="detail">
        <div className="detail-row">
          <dt>申请状态</dt>
          <dd>{takedownStatusLabels[request.status]}</dd>
        </div>
        <div className="detail-row">
          <dt>提交时间</dt>
          <dd>{formatDateTime(request.submittedAt)}</dd>
        </div>
      </dl>
      {state.stale ? (
        <p className="notice notice-error" role="alert">
          影响已变化，请重新读取影响并重新确认。
        </p>
      ) : null}
      {state.impact ? (
        <ImpactFacts impact={state.impact} />
      ) : (
        <div className="actions">
          <button type="button" className="button" disabled={action.busy} onClick={readImpact}>
            读取撤下影响
          </button>
        </div>
      )}
    </>
  );
}

export function TakedownRejectPanel({
  requestId,
  state,
  onDone,
}: {
  requestId: string;
  state: TakedownState;
  onDone: () => void;
}) {
  const client = useQueryClient();
  const action = useAction();
  const [reason, setReason] = useState("");

  function reject() {
    if (state.impact === undefined) return;
    const fingerprint = state.impact.fingerprint;
    void action.run(() =>
      state.run(async () => {
        if (reason.trim() === "") throw new Error("驳回必须填写理由。");
        await api.materials.decideMaterialTakedown(requestId, {
          decision: "REJECT",
          reason: reason.trim(),
          fingerprint,
        });
        state.reset();
        onDone();
        await client.invalidateQueries({ queryKey: materialKeys.all });
        return "已驳回撤下申请。";
      }),
    );
  }

  return (
    <div className="reject-panel">
      <label className="field">
        <span>驳回理由</span>
        <textarea rows={3} value={reason} onChange={(event) => setReason(event.target.value)} />
      </label>
      <div className="actions">
        <button
          type="button"
          className="button button-danger"
          disabled={action.busy}
          onClick={reject}
        >
          确认驳回
        </button>
        <button type="button" className="button" disabled={action.busy} onClick={onDone}>
          取消
        </button>
      </div>
    </div>
  );
}

export function TakedownDecisionActions({
  requestId,
  state,
}: {
  requestId: string;
  state: TakedownState;
}) {
  const client = useQueryClient();
  const action = useAction();
  const [rejecting, setRejecting] = useState(false);

  function confirmImpact() {
    if (state.impact === undefined) return;
    const fingerprint = state.impact.fingerprint;
    void action.run(() =>
      state.run(async () => {
        await api.materials.confirmMaterialTakedown(requestId, { fingerprint });
        state.setConfirmed(true);
        state.setStale(false);
        await client.invalidateQueries({ queryKey: materialKeys.all });
        return "已确认撤下影响。";
      }),
    );
  }

  function approve() {
    if (state.impact === undefined) return;
    const fingerprint = state.impact.fingerprint;
    void action.run(() =>
      state.run(async () => {
        await api.materials.decideMaterialTakedown(requestId, { decision: "APPROVE", fingerprint });
        state.reset();
        await client.invalidateQueries({ queryKey: materialKeys.all });
        return "已批准撤下。";
      }),
    );
  }

  function withdraw() {
    void action.run(() =>
      state.run(async () => {
        await api.materials.withdrawMaterialTakedown(requestId);
        state.reset();
        await client.invalidateQueries({ queryKey: materialKeys.all });
        return "已撤回撤下申请。";
      }),
    );
  }

  return (
    <>
      <div className="actions">
        <button
          type="button"
          className="button button-primary"
          disabled={action.busy || state.impact === undefined}
          onClick={confirmImpact}
        >
          确认影响
        </button>
        <button
          type="button"
          className="button"
          disabled={action.busy || !state.confirmed || state.impact === undefined}
          onClick={approve}
        >
          批准撤下
        </button>
        <button
          type="button"
          className="button"
          disabled={action.busy || !state.confirmed || state.impact === undefined}
          onClick={() => setRejecting(true)}
        >
          驳回申请
        </button>
        <button type="button" className="button" disabled={action.busy} onClick={withdraw}>
          撤回申请
        </button>
      </div>
      {rejecting ? (
        <TakedownRejectPanel
          requestId={requestId}
          state={state}
          onDone={() => setRejecting(false)}
        />
      ) : null}
    </>
  );
}
