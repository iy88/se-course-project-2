import { useQuery, type QueryKey } from "@tanstack/react-query";
import { ApiError, type components } from "@project2/api-client";
import { NavigationIcon } from "@project2/ui/shell";
import { useId } from "react";
import type { AccountApi, Identity } from "./types";
import "./quota.css";

type QuotaView = components["schemas"]["MyLlmQuotaView"];
type QuotaWindow = components["schemas"]["QuotaWindow"];

export const shanghaiTime = new Intl.DateTimeFormat("zh-CN", {
  timeZone: "Asia/Shanghai",
  year: "numeric",
  month: "long",
  day: "numeric",
  hour: "2-digit",
  minute: "2-digit",
  hour12: false,
});
const credits = new Intl.NumberFormat("zh-CN", {
  minimumFractionDigits: 2,
  maximumFractionDigits: 2,
});
const usagePercent = new Intl.NumberFormat("zh-CN", { style: "percent", maximumFractionDigits: 2 });
export const stateLabels: Record<string, string> = {
  UNSTARTED: "尚未开始",
  ACTIVE: "使用中",
  EXHAUSTED: "已用完",
};

export function creditAmount(value: unknown): string {
  if (typeof value !== "number" || !Number.isFinite(value) || value < 0) return "未知";
  return credits.format(value);
}

export function creditText(value: unknown): string {
  const amount = creditAmount(value);
  return amount === "未知" ? amount : `${amount} credits`;
}

export function quotaFraction(
  window: QuotaWindow | null | undefined,
  key: "remainingCost" | "settledCost",
) {
  const limit = window?.limit;
  const cost = window?.[key];
  if (
    typeof limit !== "number" ||
    typeof cost !== "number" ||
    !Number.isFinite(limit) ||
    !Number.isFinite(cost) ||
    limit <= 0 ||
    cost < 0
  ) {
    return null;
  }
  return key === "remainingCost" ? Math.min(1, cost / limit) : cost / limit;
}

export function validDate(value: unknown): Date | null {
  if (typeof value !== "string") return null;
  const date = new Date(value);
  return Number.isNaN(date.getTime()) ? null : date;
}

/** Copy for a failed self quota read; the caller keeps its retry control visible. */
function llmQuotaErrorMessage(error: unknown): string {
  if (!(error instanceof ApiError)) {
    return "暂时无法加载模型调用额度，请稍后重试。";
  }
  if (error.status === 401) return "登录状态已失效，请重新登录后查看。";
  if (error.status === 403) return "当前账号不适用模型调用额度。";
  if (error.status === 503 || error.status === undefined) {
    return "模型调用额度暂不可用，请稍后重试。";
  }
  return "暂时无法加载模型调用额度，请稍后重试。";
}

type AccountQuotaProps = {
  identity: Identity;
  accountApi: Pick<AccountApi, "llmQuota">;
  queryKey: QueryKey;
};

export function useAccountQuota({ identity, accountApi, queryKey }: AccountQuotaProps) {
  const mode = identity.accessLevel === "ADMIN" ? "ADMIN_EXEMPT" : "STUDENT_OR_TEACHER";
  return useQuery({
    refetchOnWindowFocus: true,
    queryKey: [...queryKey, mode],
    queryFn: async () => {
      const view = await accountApi.llmQuota();
      if (view?.accountId !== identity.accountId || view.quotaMode !== mode) {
        throw new Error("Unexpected quota identity or mode.");
      }
      return view;
    },
    staleTime: 0,
    gcTime: 0,
    retry: false,
  });
}

export function AccountQuotaPanel(props: AccountQuotaProps) {
  const query = useAccountQuota(props);
  const exempt = props.identity.accessLevel === "ADMIN";
  return (
    <section
      id="model-quota"
      className="panel account-panel quota-panel"
      aria-labelledby="account-quota-title"
    >
      <div className="quota-heading">
        <div>
          <h2 id="account-quota-title">模型调用额度{exempt && <UnlimitedIcon />}</h2>
          <p className="muted account-note">
            {exempt
              ? "管理员不限额，以下为本人最近的调用用量。"
              : "额度按 Token 用量折算为 credits。请求处理期间会预留额度。"}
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

type AdminUsage = Pick<components["schemas"]["AdminExemptUsageView"], "fiveHour" | "sevenDay">;

export function UnlimitedIcon() {
  return (
    <span className="quota-infinity" role="img" aria-label="不限额" title="不限额">
      <svg viewBox="0 0 28 16" width="17" height="11" fill="none" aria-hidden="true">
        <path
          d="M14 8C11.2 4.2 9.5 2.5 7 2.5a5.5 5.5 0 0 0 0 11c5.2 0 8.8-11 14-11a5.5 5.5 0 0 1 0 11C18.5 13.5 16.8 11.8 14 8Z"
          stroke="currentColor"
          strokeWidth="2.4"
        />
      </svg>
    </span>
  );
}

export function ExemptWindows({ usage }: { usage: AdminUsage }) {
  return (
    <>
      <ExemptWindow label="近 5 小时" usage={usage.fiveHour} />
      <ExemptWindow label="近 7 天" usage={usage.sevenDay} />
    </>
  );
}

function ExemptWindow({
  label,
  usage,
}: {
  label: string;
  usage: components["schemas"]["ExemptUsageWindow"];
}) {
  const { callCount, knownCost, missingCostCount } = usage;
  const allMissing = callCount > 0 && missingCostCount === callCount;
  return (
    <article className="quota-exempt-window" aria-label={label}>
      <div className="quota-exempt-caption">
        <strong>{label}</strong>
        <span>
          {allMissing || !Number.isFinite(knownCost) || knownCost < 0 ? (
            "用量未知"
          ) : (
            <>
              {credits.format(knownCost)} <small>credits</small>
            </>
          )}
        </span>
      </div>
      <div className="quota-unlimited" aria-hidden="true" />
      {missingCostCount > 0 ? (
        <span className="muted">有 {missingCostCount} 次调用缺少成本，未计入</span>
      ) : null}
    </article>
  );
}

type MeteredWindows = {
  fiveHour: QuotaWindow | components["schemas"]["AdminQuotaWindow"];
  sevenDay: QuotaWindow | components["schemas"]["AdminQuotaWindow"];
};

export function QuotaWindows({
  view,
}: {
  view: QuotaView | components["schemas"]["AccountQuotaDetail"];
}) {
  if (view.quotaMode === "ADMIN_EXEMPT") {
    const usage = "observedAt" in view ? view : view.exemptUsage;
    return usage ? (
      <div className="quota-window-grid">
        <ExemptWindows usage={usage} />
      </div>
    ) : (
      <p role="alert">用量暂不可用。</p>
    );
  }
  return <MeteredQuotaWindows view={view} />;
}

function MeteredQuotaWindows({ view }: { view: MeteredWindows }) {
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
  const used = quotaFraction(window, "settledCost");
  const amount = creditText(window?.settledCost);
  const usage = used === null ? amount : `${amount}（${usagePercent.format(used)}）`;
  return (
    <div className="quota-meter">
      <div className="quota-meter-caption">
        {temporarilyOccupied ? (
          <span>额度暂被占用，稍后重试。</span>
        ) : showsReset ? (
          <span>
            {resetAt ? (
              <>
                北京时间{" "}
                <time dateTime={resetAt.toISOString()}>{shanghaiTime.format(resetAt)}</time> 重置
              </>
            ) : (
              "重置时间未知"
            )}
          </span>
        ) : null}
        <span className="quota-used">
          已用 <strong>{usage}</strong>
        </span>
      </div>
      {used !== null ? (
        <progress
          className="quota-progress"
          aria-label={`${label}已用比例`}
          aria-valuetext={`已用 ${usage}`}
          value={Math.min(1, used)}
          max={1}
        />
      ) : null}
    </div>
  );
}

function QuotaWindowCard({
  label,
  window,
}: {
  label: string;
  window?: MeteredWindows["fiveHour"] | null;
}) {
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
        {window && "reservedCost" in window ? (
          <div>
            <dt>在途</dt>
            <dd>{creditText(window.reservedCost)}</dd>
          </div>
        ) : null}
        <div>
          <dt>额度上限</dt>
          <dd>{creditText(window?.limit)}</dd>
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
