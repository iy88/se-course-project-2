import type { components } from "@project2/api-client";
import type { QuotaIndicatorProps } from "../../../src/features/qa/component-types";
import { quotaPercent, shanghaiTime } from "../../../src/features/qa/format";

type QuotaWindow = components["schemas"]["QuotaWindow"];

function QuotaWindowRow({ label, window }: { label: string; window?: QuotaWindow | null }) {
  if (!window) return null;
  const limit = window.limit ?? 0;
  const settledPercent = quotaPercent(window.settledCost ?? 0, limit);
  const remainingPercent =
    typeof window.remainingCost === "number" ? quotaPercent(window.remainingCost, limit) : null;
  const resetAt = window.windowEndsAt ? new Date(window.windowEndsAt) : null;
  const exhausted = window.quotaWindowState === "EXHAUSTED";
  const resetLabel =
    window.quotaWindowState === "UNSTARTED"
      ? "尚未开始计时"
      : resetAt && !Number.isNaN(resetAt.getTime())
        ? `重置 ${shanghaiTime.format(resetAt)}`
        : exhausted
          ? "等待窗口重置"
          : "重置时间未知";
  return (
    <div className="qa-quota-window">
      <div className="qa-quota-window-head">
        <span>{label}</span>
        <span className="qa-quota-percent">{exhausted ? "已用完" : `已用 ${settledPercent}%`}</span>
      </div>
      <div
        className={`qa-quota-track${exhausted ? " is-exhausted" : ""}`}
        role="progressbar"
        aria-label={`${label}已结算额度`}
        aria-valuemin={0}
        aria-valuemax={100}
        aria-valuenow={settledPercent}
      >
        <span style={{ width: `${settledPercent}%` }} />
      </div>
      <div className="qa-quota-meta">
        <span>{resetLabel}</span>
        {remainingPercent !== null ? <span>剩余 {remainingPercent}%</span> : null}
      </div>
      {remainingPercent === 0 && !exhausted ? <p className="qa-quota-note">额度暂被占用</p> : null}
    </div>
  );
}

export function DefaultQuotaIndicator({
  view,
  onRefresh,
  loading,
  failed,
  admin,
}: QuotaIndicatorProps) {
  return (
    <section className="qa-quota" aria-label="模型调用额度">
      <div className="qa-quota-head">
        <h2>调用额度</h2>
        {!admin && onRefresh ? (
          <button type="button" className="link-button" disabled={loading} onClick={onRefresh}>
            {loading ? "刷新中…" : "刷新"}
          </button>
        ) : null}
      </div>
      {admin ? <p className="muted">管理员不受额度限制。</p> : null}
      {!admin && failed ? <p className="muted">额度信息暂时不可用。</p> : null}
      {!admin && !failed && !view && loading ? <p className="muted">正在读取额度…</p> : null}
      {!admin && view ? (
        <>
          <QuotaWindowRow label="5 小时" window={view.fiveHour} />
          <QuotaWindowRow label="7 天" window={view.sevenDay} />
        </>
      ) : null}
    </section>
  );
}
