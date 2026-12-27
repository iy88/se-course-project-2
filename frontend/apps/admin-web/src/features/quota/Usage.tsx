import { creditAmount, creditText, QuotaWindows, UnlimitedIcon } from "@project2/account-ui/quota";
import { useQuery } from "@tanstack/react-query";
import { modelCallPurposeLabels } from "../../labels";
import { api } from "../../api";
import {
  amount,
  dateText,
  quotaKey,
  quotaLabels,
  usageLabels,
  type Detail,
  type Summary,
  type WindowUsage,
} from "./api";
import "./quota.css";

function windowStatus(window: WindowUsage) {
  if (window.quotaWindowState === "UNSTARTED") return "尚未开始";
  if (window.quotaWindowState === "EXHAUSTED") return "已耗尽";
  if (window.remainingCost === 0) return "额度暂被占用";
  return "使用中";
}

function usageCell(title: string, window: WindowUsage | null | undefined, exempt: boolean) {
  return (
    <td data-field={title}>
      {window && !exempt ? (
        <>
          <strong>已结算 {creditAmount(window.settledCost)}</strong>
          <small>
            剩余 {creditAmount(window.remainingCost)} · 在途 {creditAmount(window.reservedCost)}
          </small>
          <small>
            {windowStatus(window)}
            {window.windowEndsAt ? ` · ${dateText(window.windowEndsAt)} 到期` : ""}
          </small>
        </>
      ) : exempt ? (
        "—"
      ) : (
        "未知"
      )}
    </td>
  );
}
export function SummaryCells({ summary }: { summary?: Summary | null }) {
  const exempt = summary?.quotaState === "EXEMPT";
  const epochs = summary
    ? [summary.policyRevision, summary.globalResetEpoch, summary.accountResetEpoch]
    : [];
  const hasEpochs =
    epochs.length === 3 &&
    epochs.every((value) => typeof value === "number" && Number.isFinite(value));
  return (
    <>
      <td data-field="额度状态">
        <span className="budget-badge" data-quota={summary?.quotaState}>
          {summary ? quotaLabels[summary.quotaState] : "未知"}
        </span>
        {summary && hasEpochs ? (
          <small>
            策略 {summary.policyRevision} · 全局 {summary.globalResetEpoch} · 账号{" "}
            {summary.accountResetEpoch}
          </small>
        ) : null}
      </td>
      {usageCell("5 小时", summary?.fiveHour, exempt)}
      {usageCell("7 天", summary?.sevenDay, exempt)}
      <td data-field="最近使用">{dateText(summary?.lastConsumedAt ?? null)}</td>
    </>
  );
}
function RawUsage({ raw }: { raw: Detail["rawUsage"] }) {
  return (
    <dl className="budget-facts">
      {(Object.keys(usageLabels) as (keyof typeof usageLabels)[]).map((key) => (
        <div key={key}>
          <dt>{usageLabels[key]}</dt>
          <dd>{amount(raw?.[key])}</dd>
        </div>
      ))}
    </dl>
  );
}
const usageStages = new Map(Object.entries(modelCallPurposeLabels));
const scopes: Record<string, string> = {
  ALL: "全部账号",
  SELECTED: "所选账号",
  POLICY: "策略更新",
};
function UsageHistory({ detail }: { detail: Detail }) {
  return (
    <>
      <h4>调用用量</h4>
      <RawUsage raw={detail.rawUsage} />
      {detail.usageByStage.map((item) => (
        <details key={item.stage}>
          <summary>
            {usageStages.get(item.stage) ?? "其他调用"} · {amount(item.attempts)} 次 ·{" "}
            {creditText(item.settledCost)}
          </summary>
          <RawUsage raw={item.rawUsage} />
        </details>
      ))}
      {detail.usageByModel.map((item) => (
        <details key={JSON.stringify([item.modelId, item.pricingVersion])}>
          <summary>
            {item.modelId}（{item.pricingVersion}） · {amount(item.attempts)} 次 ·{" "}
            {creditText(item.settledCost)}
          </summary>
          <RawUsage raw={item.rawUsage} />
        </details>
      ))}
      <h4>最近重置</h4>
      {detail.recentResets.length === 0 ? (
        <p className="panel-hint">暂无重置记录。</p>
      ) : (
        detail.recentResets.map((item) => (
          <p key={item.resetId}>
            {dateText(item.effectiveAt)} · {scopes[item.scope] ?? "其他范围"} · {item.reason}
          </p>
        ))
      )}
    </>
  );
}
export function QuotaDetail({ accountId }: { accountId: string }) {
  const query = useQuery({
    queryKey: [...quotaKey, accountId],
    queryFn: () =>
      api.request<Detail>(`/admin/accounts/${encodeURIComponent(accountId)}/llm-quota`),
    retry: false,
    gcTime: 0,
  });
  if (query.isPending) return <p role="status">正在读取额度…</p>;
  const detail = query.data;
  if (query.isError || detail?.accountId !== accountId)
    return (
      <p role="alert" className="notice notice-error">
        额度详情暂不可用。
        <button className="link-button" onClick={() => void query.refetch()}>
          重试
        </button>
      </p>
    );
  return (
    <section className="budget-detail" aria-label="模型额度">
      <h3>模型额度{detail.quotaMode === "ADMIN_EXEMPT" && <UnlimitedIcon />}</h3>
      <p className="panel-hint">
        策略版本 {detail.policyRevision} · 全局代次 {detail.globalResetEpoch} · 账号代次{" "}
        {detail.accountResetEpoch} · 北京时间
      </p>
      <QuotaWindows view={detail} />
      {detail.quotaMode !== "ADMIN_EXEMPT" ? (
        <>
          <p>
            超额 {creditText(detail.debtCost)} · 最近使用 {dateText(detail.lastConsumedAt)}
          </p>
          <UsageHistory detail={detail} />
        </>
      ) : null}
    </section>
  );
}
