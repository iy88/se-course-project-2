import type { QueryClient } from "@tanstack/react-query";
import type { components, QuotaIndicatorProps } from "@project2/api-client";
import {
  ExemptWindows,
  UnlimitedIcon,
  quotaFraction,
  shanghaiTime,
  stateLabels,
  useAccountQuota,
  validDate,
} from "@project2/account-ui/quota";
import { NavigationIcon } from "@project2/ui/shell";
import { api } from "../../api";
import { protectedQueryKey, type Identity } from "../../identity";
import "./quota.css";

type QuotaWindow = components["schemas"]["QuotaWindow"];
const percent = new Intl.NumberFormat("zh-CN", { style: "percent", maximumFractionDigits: 1 });

export function invalidateQuota(client: QueryClient, identity: Identity) {
  return client.invalidateQueries({ queryKey: protectedQueryKey(identity, "llm-quota") });
}

export function useMyQuota(identity: Identity) {
  return useAccountQuota({
    identity,
    accountApi: api.account,
    queryKey: protectedQueryKey(identity, "llm-quota"),
  });
}

function SidebarWindow({ label, window }: { label: string; window?: QuotaWindow | null }) {
  const settled = quotaFraction(window, "settledCost");
  const remaining = quotaFraction(window, "remainingCost");
  const reset = validDate(window?.windowEndsAt);
  const state = window?.quotaWindowState;
  const occupied = state === "ACTIVE" && remaining === 0;
  return (
    <div className="quota-compact-window" data-quota={state}>
      <div className="quota-compact-row">
        <strong>{label}</strong>
        <span>已结算 {settled === null ? "未知" : percent.format(settled)}</span>
      </div>
      {settled !== null ? (
        <progress
          className="quota-progress"
          aria-label={`${label}已结算额度`}
          aria-valuetext={percent.format(settled)}
          value={Math.min(1, settled)}
          max={1}
        />
      ) : null}
      <div className="quota-compact-row">
        <span>{occupied ? "暂被占用" : (stateLabels[state ?? ""] ?? "未知")}</span>
        <span>剩余 {remaining === null ? "未知" : percent.format(remaining)}</span>
      </div>
      {occupied ? (
        <span>稍后重试</span>
      ) : state === "ACTIVE" || state === "EXHAUSTED" ? (
        <span>
          重置时间{" "}
          {reset ? (
            <time dateTime={reset.toISOString()}>{shanghaiTime.format(reset)}</time>
          ) : (
            "未知"
          )}
        </span>
      ) : null}
    </div>
  );
}

export function QuotaIndicator({ view, loading, failed, onRefresh }: QuotaIndicatorProps) {
  if (!view && loading) return <p role="status">正在加载额度…</p>;
  if (failed || !view)
    return (
      <div role="alert">
        额度暂不可用。
        {onRefresh ? (
          <button type="button" className="link-button" disabled={loading} onClick={onRefresh}>
            重试
          </button>
        ) : null}
      </div>
    );
  return (
    <section aria-label="模型调用额度" className="quota-compact" aria-busy={loading}>
      <div className="quota-compact-row">
        <h2>调用额度{view.quotaMode === "ADMIN_EXEMPT" && <UnlimitedIcon />}</h2>
        {onRefresh ? (
          <button
            className="qa-icon-button"
            type="button"
            disabled={loading}
            onClick={onRefresh}
            aria-label="刷新额度"
            title="刷新额度"
            aria-busy={loading}
          >
            <NavigationIcon name="refresh" />
          </button>
        ) : null}
      </div>
      {view.quotaMode === "ADMIN_EXEMPT" ? (
        <ExemptWindows usage={view} />
      ) : (
        <>
          <SidebarWindow label="5 小时" window={view.fiveHour} />
          <SidebarWindow label="7 天" window={view.sevenDay} />
        </>
      )}
    </section>
  );
}
