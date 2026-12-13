import type { ReactNode } from "react";
import { Link } from "@tanstack/react-router";
import type { StatisticsFailure } from "../statistics-failure";
import type { StatisticsSectionPath } from "./StatisticsSubnav";

/** The card reads one endpoint on its own; the page never depends on another card succeeding. */
export type StatisticsCardState = "loading" | "failed" | "ready";

export type StatisticsCardQuery = {
  state: StatisticsCardState;
  failure?: StatisticsFailure;
  onRetry: () => void;
};

/**
 * One overview card: an icon, the metric name, its number, the short definition, and the sub-page
 * that explains it. Loading, failure and value are mutually exclusive, so a failed card keeps its
 * frame without printing a number nobody measured.
 */
export function StatisticsCard({
  icon,
  label,
  hint,
  link,
  query,
  children,
}: {
  icon: ReactNode;
  label: string;
  hint: string;
  link: { to: StatisticsSectionPath; label: string };
  query: StatisticsCardQuery;
  children?: ReactNode;
}) {
  return (
    <article className="statistics-card" aria-label={label} data-state={query.state}>
      <div className="statistics-card-head">
        <span className="statistics-card-icon" aria-hidden="true">
          {icon}
        </span>
        <h3 className="statistics-card-label">{label}</h3>
      </div>
      {query.state === "loading" ? (
        <div className="statistics-card-skeleton" role="status" aria-busy="true">
          <span className="visually-hidden">正在加载{label}…</span>
        </div>
      ) : null}
      {query.state === "failed" ? (
        <div className="statistics-card-failure" role="alert">
          <p className="statistics-card-value">暂不可用</p>
          <p className="panel-hint">
            {query.failure === undefined ? "统计暂不可用，请稍后重试。" : query.failure.message}
          </p>
          <button type="button" className="button button-sm" onClick={query.onRetry}>
            重试
          </button>
        </div>
      ) : null}
      {query.state === "ready" ? <div className="statistics-card-body">{children}</div> : null}
      <p className="panel-hint statistics-card-hint">{hint}</p>
      <Link to={link.to} className="statistics-card-link">
        {link.label}
      </Link>
    </article>
  );
}

/** The number a card leads with, formatted with thousands separators. */
export function StatisticsCardValue({ children }: { children: ReactNode }) {
  return <p className="statistics-card-value">{children}</p>;
}

/** One line under the number that names how the value is made up. */
export function StatisticsCardDetail({ children }: { children: ReactNode }) {
  return <p className="statistics-card-detail">{children}</p>;
}
