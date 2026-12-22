import { ApiError } from "@project2/api-client";
import type { LlmQuotaPolicyUpdateRequest, LlmQuotaResetRequest } from "@project2/api-client";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useEffect, useRef, useState, type FormEvent } from "react";
import { protectedQueryKey } from "../../identity";
import { api } from "../../api";

import {
  amount,
  dateText,
  changeError,
  submitChange,
  usePolicy,
  type Change,
  type ChangeReceipt,
  type ChangeRequest,
  type Policy,
  type SelectionBaseline,
} from "./api";
import { QuotaFormActions } from "./QuotaFormActions";
import "./quota.css";

type Props = {
  onStale: () => void;
  targets: string[];
  change: Change;
  onClose: () => void;
  onSuccess: (message: string) => void;
};
const titles = { SELECTED: "重置所选账号额度", ALL: "重置全部账号额度", POLICY: "调整额度策略" };
const confirmation = "RESET_ALL_USERS";

function PolicySummary({ policy, baseline }: { policy: Policy; baseline?: SelectionBaseline }) {
  return (
    <div className="budget-summary">
      <div>
        <strong>5 小时 · {amount(policy.fiveHourCostLimit)}</strong>
        <strong>7 天 · {amount(policy.sevenDayCostLimit)}</strong>
      </div>
      <p>
        单位 {policy.costUnit} · 计价版本 {policy.pricingVersion}
      </p>
      {baseline ? (
        <p>
          选择基线：策略版本 {baseline.expectedPolicyRevision} · 全局重置代次{" "}
          {baseline.expectedGlobalResetEpoch}
        </p>
      ) : (
        <p>
          策略版本 {policy.revision} · 全局重置代次 {policy.globalResetEpoch}
        </p>
      )}
      <p>
        {policy.updatedBy?.displayName ?? "系统初始化"} · {dateText(policy.updatedAt)}（北京）
      </p>
    </div>
  );
}
function receiptText(receipt: ChangeReceipt, scope: Change["scope"]) {
  const action =
    scope === "POLICY"
      ? "已更新策略并重置全部账号"
      : scope === "ALL"
        ? "已重置全部账号"
        : `已重置 ${"affectedAccounts" in receipt ? receipt.affectedAccounts : 0} 个账号`;
  const details: string[] = [];
  if ("resetId" in receipt) details.push(`重置编号 ${receipt.resetId}`);
  if ("policy" in receipt) details.push(`策略版本 ${receipt.policy.revision}`);
  details.push(`全局重置代次 ${receipt.globalResetEpoch}`);
  return `${action}。${dateText(receipt.effectiveAt)}（北京时间）生效 · ${details.join(" · ")}`;
}
function Limits({ policy }: { policy: Policy }) {
  return (
    <>
      <div className="budget-pair">
        <label className="field">
          5 小时额度
          <input
            type="number"
            required
            min="0.000001"
            step="0.000001"
            name="fiveHourCostLimit"
            defaultValue={policy.fiveHourCostLimit}
          />
        </label>
        <label className="field">
          7 天额度
          <input
            type="number"
            required
            min="0.000001"
            step="0.000001"
            name="sevenDayCostLimit"
            defaultValue={policy.sevenDayCostLimit}
          />
        </label>
      </div>
      <label className="field">
        计价版本
        <input
          required
          name="pricingVersion"
          defaultValue={policy.pricingVersion}
          pattern=".*\S.*"
        />
      </label>
    </>
  );
}
function buildBody(change: Change, policy: Policy, data: FormData): ChangeRequest {
  const reason = String(data.get("reason")).trim();
  if (change.scope === "POLICY") {
    const body: LlmQuotaPolicyUpdateRequest = {
      expectedRevision: policy.revision,
      reason,
      pricingVersion: String(data.get("pricingVersion")).trim(),
      fiveHourCostLimit: Number(data.get("fiveHourCostLimit")),
      sevenDayCostLimit: Number(data.get("sevenDayCostLimit")),
    };
    return body;
  }
  if (change.scope === "ALL") {
    const body: LlmQuotaResetRequest = {
      scope: "ALL",
      expectedPolicyRevision: policy.revision,
      reason,
      confirmation: String(data.get("confirmation")) as "RESET_ALL_USERS",
    };
    return body;
  }
  const body: LlmQuotaResetRequest = {
    scope: "SELECTED",
    selectedAccounts: [...change.selectedAccounts]
      .map(({ accountId, expectedAccountResetEpoch }) => ({
        accountId,
        expectedAccountResetEpoch,
      }))
      .sort((left, right) => left.accountId.localeCompare(right.accountId)),
    expectedPolicyRevision: change.expectedPolicyRevision,
    expectedGlobalResetEpoch: change.expectedGlobalResetEpoch,
    reason,
  };
  return body;
}
function ChangeForm({
  change,
  policy,
  count,
  targets,
  onClose,
  onSuccess,
  onReload,
}: { policy: Policy; count: number; onReload: () => void } & Props) {
  const [error, setError] = useState("");
  const cancel = useRef<HTMLButtonElement>(null);
  const [blocked, setBlocked] = useState(false);
  const [pending, setPending] = useState(false);
  const [review, setReview] = useState<ChangeRequest>();
  useEffect(() => {
    cancel.current?.focus({ preventScroll: true });
  }, [review]);
  const key = useRef<{ payload: string; key: string } | null>(null);
  const client = useQueryClient();

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (pending || blocked) return;
    setError("");
    if (!review) {
      const body = buildBody(change, policy, new FormData(event.currentTarget));
      if (!body.reason) {
        setError("请填写操作原因。");
        return;
      }
      setReview(body);
      return;
    }
    const payload = JSON.stringify(review);
    if (key.current?.payload !== payload) key.current = { payload, key: crypto.randomUUID() };
    setPending(true);
    try {
      const receipt = await submitChange(change.scope, review, key.current.key);
      void client.invalidateQueries({ queryKey: protectedQueryKey("accounts") });
      onSuccess(receiptText(receipt, change.scope));
    } catch (failure) {
      setError(changeError(failure));
      setBlocked(failure instanceof ApiError && failure.status === 409);
    } finally {
      setPending(false);
    }
  }
  return (
    <form className="form" onSubmit={submit}>
      <PolicySummary
        policy={policy}
        baseline={
          change.scope === "SELECTED"
            ? {
                expectedPolicyRevision: change.expectedPolicyRevision,
                expectedGlobalResetEpoch: change.expectedGlobalResetEpoch,
              }
            : undefined
        }
      />
      <ChangeFields
        change={change}
        policy={policy}
        review={review}
        count={count}
        targets={targets}
      />{" "}
      {error ? (
        <p role="alert" className="notice notice-error">
          {error}
        </p>
      ) : null}
      <QuotaFormActions
        pending={pending}
        review={review}
        blocked={blocked}
        scope={change.scope}
        cancelRef={cancel}
        onClose={onClose}
        onReload={onReload}
        onBack={() => {
          setReview(undefined);
          setError("");
        }}
      />
    </form>
  );
}
export function QuotaDialog(props: Props) {
  const dialog = useRef<HTMLDialogElement>(null);
  const policy = usePolicy();
  const count = useQuery({
    queryKey: protectedQueryKey("accounts", "all-count"),
    queryFn: async () => {
      const pages = await Promise.all(
        (["STUDENT", "TEACHER"] as const).map((role) =>
          api.adminAccounts.list({ role, page: 1, size: 1 }),
        ),
      );
      return pages.reduce((n, page) => n + page.total, 0);
    },
    enabled: props.change.scope !== "SELECTED",
    retry: false,
    gcTime: 0,
  });
  const affected =
    props.change.scope === "SELECTED" ? props.change.selectedAccounts.length : count.data;
  useEffect(() => {
    const el = dialog.current;
    const trigger = document.activeElement;
    el?.showModal();
    return () => {
      el?.close();
      if (trigger instanceof HTMLElement) trigger.focus({ preventScroll: true });
    };
  }, []);
  function reload() {
    void policy.refetch();
    if (props.change.scope !== "SELECTED") void count.refetch();
  }
  return (
    <dialog
      ref={dialog}
      className="confirm-dialog budget-dialog"
      aria-labelledby="budget-title"
      onCancel={(event) => {
        event.preventDefault();
        if (!dialog.current?.querySelector('button[type="submit"]:disabled')) props.onClose();
      }}
    >
      <div className="confirm-dialog-card">
        <h3 id="budget-title">{titles[props.change.scope]}</h3>
        {policy.isError || count.isError ? (
          <>
            <p role="alert">无法获取当前额度策略或账号数。</p>
            <div className="actions">
              <button className="button" onClick={props.onClose}>
                关闭
              </button>
              <button className="button" onClick={reload}>
                重试
              </button>
            </div>
          </>
        ) : policy.data && affected !== undefined ? (
          <ChangeForm
            {...props}
            policy={policy.data}
            count={affected}
            onReload={props.change.scope === "SELECTED" ? props.onStale : reload}
            key={props.change.scope === "SELECTED" ? "selected" : policy.dataUpdatedAt}
          />
        ) : (
          <p role="status">正在读取额度策略…</p>
        )}
      </div>
    </dialog>
  );
}

function AccountEpochs({
  change,
  review,
  targets,
}: {
  change: Change;
  review: ChangeRequest;
  targets: string[];
}) {
  if (change.scope !== "SELECTED" || !("selectedAccounts" in review)) return null;
  const labels = new Map(
    change.selectedAccounts.map(({ accountId }, index) => [accountId, targets[index] ?? accountId]),
  );
  return (
    <p>
      账号代次：
      {review.selectedAccounts
        .map(
          (item) =>
            `${labels.get(item.accountId) ?? item.accountId}（${item.expectedAccountResetEpoch}）`,
        )
        .join("、")}
    </p>
  );
}
function ChangeFields({
  change,
  policy,
  review,
  count,
  targets,
}: {
  change: Change;
  policy: Policy;
  review?: ChangeRequest;
  count: number;
  targets: string[];
}) {
  const global = change.scope !== "SELECTED";
  return (
    <>
      {" "}
      <p className="budget-warning">
        {global
          ? `将立即重置全部账号额度（共 ${count} 个学生和教师账号）。此操作不可撤销。`
          : `将重置 ${count} 个账号：${targets.join("、")}。`}
        两窗计时将在下次获得调用授权时重新开始。
      </p>
      <fieldset hidden={Boolean(review)} className="budget-fields" disabled={Boolean(review)}>
        {change.scope === "POLICY" ? <Limits policy={policy} /> : null}
        <label className="field">
          操作原因
          <textarea required name="reason" maxLength={500} rows={3} />
        </label>
        {change.scope === "ALL" ? (
          <label className="field">
            输入 {confirmation} 确认
            <input name="confirmation" autoComplete="off" required pattern={confirmation} />
          </label>
        ) : null}
      </fieldset>
      {review ? (
        <div className="budget-review">
          {"pricingVersion" in review ? (
            <p>
              新额度：5 小时 {amount(review.fiveHourCostLimit)}，7 天{" "}
              {amount(review.sevenDayCostLimit)} · 计价版本 {review.pricingVersion}
            </p>
          ) : null}
          <AccountEpochs change={change} review={review} targets={targets} />
          <p>操作原因：{review.reason}</p>
        </div>
      ) : null}
    </>
  );
}
