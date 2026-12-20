import { useQuery, type QueryClient } from "@tanstack/react-query";
import type { components } from "@project2/api-client";
import { NavigationIcon } from "@project2/ui/shell";
import { useId } from "react";
import { api } from "../../api";
import { protectedQueryKey, type Identity } from "../../identity";
import { llmQuotaErrorMessage } from "../../messages";
import "./quota.css";

type QuotaView = components["schemas"]["MyLlmQuotaView"];
type QuotaWindow = components["schemas"]["QuotaWindow"];

const shanghaiTime = new Intl.DateTimeFormat("zh-CN", {
  timeZone: "Asia/Shanghai",
  year: "numeric",
  month: "long",
  day: "numeric",
  hour: "2-digit",
  minute: "2-digit",
  hour12: false,
});
const credits = new Intl.NumberFormat("zh-CN", { maximumFractionDigits: 12 });
const percent = new Intl.NumberFormat("zh-CN", { style: "percent", maximumFractionDigits: 1 });
const stateLabels: Record<string, string> = {
  UNSTARTED: "尚未开始",
  ACTIVE: "使用中",
  EXHAUSTED: "已用完",
};

export function creditText(value: unknown): string {
  if (typeof value !== "number" || !Number.isFinite(value) || value < 0) return "未知";
  return `${credits.format(value)} credits`;
}

function remainingFraction(window: QuotaWindow | null | undefined): number | null {
  const limit = window?.limit;
  const remaining = window?.remainingCost;
  if (
    typeof limit !== "number" ||
    typeof remaining !== "number" ||
    !Number.isFinite(limit) ||
    !Number.isFinite(remaining) ||
    limit <= 0 ||
    remaining < 0
  ) {
    return null;
  }
  return Math.min(1, remaining / limit);
}

function validDate(value: unknown): Date | null {
  if (typeof value !== "string") return null;
  const date = new Date(value);
  return Number.isNaN(date.getTime()) ? null : date;
}

export function invalidateQuota(client: QueryClient, identity: Identity) {
  return client.invalidateQueries({ queryKey: protectedQueryKey(identity, "llm-quota") });
}
export function useMyQuota(identity: Identity) {
  return useQuery({
    enabled: identity.accessLevel !== "ADMIN",
    refetchOnWindowFocus: true,
    queryKey: protectedQueryKey(identity, "llm-quota"),
    queryFn: async () => {
      const view = await api.account.llmQuota();
      if (view?.accountId !== identity.accountId) {
        throw new Error("Quota response does not belong to the current account.");
      }
      return view;
    },
    staleTime: 0,
    gcTime: 0,
    retry: false,
  });
}
type IndicatorProps = {
  view: QuotaView | null;
  admin?: boolean;
  loading?: boolean;
  failed?: boolean;
  onRefresh?: () => void;
};
export function QuotaIndicator({ view, admin, loading, failed, onRefresh }: IndicatorProps) {
  if (admin) return <p>管理员额度豁免</p>;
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
    <aside aria-label="剩余额度" className="quota-panel" aria-busy={loading}>
      {onRefresh ? (
        <button className="link-button" type="button" disabled={loading} onClick={onRefresh}>
          刷新额度
        </button>
      ) : null}
      <QuotaWindows view={view} />
    </aside>
  );
}
export function SidebarQuota({ identity }: { identity: Identity }) {
  const query = useMyQuota(identity);
  return (
    <QuotaIndicator
      view={query.data ?? null}
      admin={identity.accessLevel === "ADMIN"}
      loading={query.isFetching}
      failed={query.isError}
      onRefresh={() => void query.refetch()}
    />
  );
}
export function AccountQuotaPanel({ identity }: { identity: Identity }) {
  const query = useMyQuota(identity);
  if (identity.accessLevel === "ADMIN") return <p>管理员额度豁免</p>;
  return (
    <section
      id="model-quota"
      className="panel account-panel quota-panel"
      aria-labelledby="account-quota-title"
    >
      <div className="quota-heading">
        <div>
          <h2 id="account-quota-title">模型调用额度</h2>
          <p className="muted account-note">
            实际 Token 用量按模型费率折算为 credits。窗口从首次取得出站授权时开始计时。
          </p>
        </div>
        {query.data && !query.isError ? (
          <button
            type="button"
            className="button button-secondary icon-button"
            aria-label={query.isFetching ? "正在刷新额度" : "刷新"}
            title="刷新额度"
            onClick={() => void query.refetch()}
            disabled={query.isFetching}
            aria-busy={query.isFetching}
          >
            <NavigationIcon name="refresh" />
          </button>
        ) : null}
      </div>
      {query.isPending ? (
        <p className="muted" role="status" aria-busy="true">
          正在加载模型调用额度…
        </p>
      ) : null}
      {query.isError ? (
        <div className="notice notice-error" role="alert">
          <span>{llmQuotaErrorMessage(query.error)}</span>
          <button
            type="button"
            className="link-button"
            onClick={() => void query.refetch()}
            disabled={query.isFetching}
          >
            {query.isFetching ? "正在重试…" : "重试"}
          </button>
        </div>
      ) : null}
      {query.data && !query.isError ? <QuotaWindows view={query.data} /> : null}
    </section>
  );
}

function QuotaWindows({ view }: { view: QuotaView }) {
  return (
    <div className="quota-window-grid">
      <QuotaWindowCard label="5 小时滚动额度" window={view.fiveHour} />
      <QuotaWindowCard label="7 天滚动额度" window={view.sevenDay} />
    </div>
  );
}

function QuotaMeter({
  label,
  window,
  temporarilyOccupied,
  showsReset,
  resetAt,
}: {
  label: string;
  window?: QuotaWindow | null;
  temporarilyOccupied: boolean;
  showsReset: boolean;
  resetAt: Date | null;
}) {
  const remaining = remainingFraction(window);
  const remainingLabel = remaining === null ? "剩余比例未知" : `剩余 ${percent.format(remaining)}`;
  return (
    <div className="quota-meter">
      <div className="quota-meter-caption">
        {temporarilyOccupied ? (
          <span>额度暂被占用，稍后重试。</span>
        ) : showsReset ? (
          <span>
            重置时间{" "}
            {resetAt ? (
              <time dateTime={resetAt.toISOString()}>{shanghaiTime.format(resetAt)}</time>
            ) : (
              "未知"
            )}
            {resetAt ? <span className="quota-timezone">（Asia/Shanghai）</span> : null}
          </span>
        ) : null}
        <span className="quota-remaining-label">{remainingLabel}</span>
      </div>
      {remaining !== null ? (
        <progress
          className="quota-progress"
          aria-label={`${label}剩余比例`}
          aria-valuetext={remainingLabel}
          value={remaining}
          max={1}
        />
      ) : null}
    </div>
  );
}

function QuotaWindowCard({ label, window }: { label: string; window?: QuotaWindow | null }) {
  const titleId = useId();
  const state = window?.quotaWindowState;
  const stateKey = typeof state === "string" ? state.toLowerCase() : "unknown";
  const temporarilyOccupied = state === "ACTIVE" && window?.remainingCost === 0;
  const stateLabel = temporarilyOccupied ? "暂被占用" : (stateLabels[state ?? ""] ?? "未知");
  const showsReset = state === "ACTIVE" || state === "EXHAUSTED";
  const resetAt = showsReset ? validDate(window?.windowEndsAt) : null;

  return (
    <article className={`quota-window quota-window-${stateKey}`} aria-labelledby={titleId}>
      <div className="quota-window-head">
        <h3 id={titleId}>{label}</h3>
        <span className={`tag quota-status quota-status-${stateKey}`}>{stateLabel}</span>
      </div>
      <QuotaMeter
        label={label}
        window={window}
        temporarilyOccupied={temporarilyOccupied}
        showsReset={showsReset}
        resetAt={resetAt}
      />
      <dl className="quota-details">
        <div className="quota-available">
          <dt>当前可用</dt>
          <dd>
            <strong>{creditText(window?.remainingCost)}</strong>
          </dd>
        </div>
        <div>
          <dt>额度上限</dt>
          <dd>{creditText(window?.limit)}</dd>
        </div>
        <div>
          <dt>已结算</dt>
          <dd>{creditText(window?.settledCost)}</dd>
        </div>
      </dl>
      {state === "UNSTARTED" ? (
        <p className="muted account-note">
          首次获得模型调用授权时开始计时。窗口到期后，下次获得授权时重新计时。
        </p>
      ) : null}
      {state === "EXHAUSTED" && resetAt ? (
        <p className="muted account-note">本窗口额度已用完，将在重置时间后恢复。</p>
      ) : null}
    </article>
  );
}
