import type { ReactNode } from "react";
import {
  StatisticsSubnav,
  StatisticsSubnavSelect,
  type StatisticsSectionPath,
} from "./StatisticsSubnav";

/**
 * The statistics area shares one frame: a narrow menu on the left and the wide content on the
 * right. Each sub-page renders its own frame, so a direct visit or a refresh selects the page it
 * belongs to without waiting for a redirect.
 */
export function StatisticsLayout({
  current,
  title,
  description,
  toolbar,
  children,
}: {
  current: StatisticsSectionPath;
  title: string;
  description?: ReactNode;
  toolbar?: ReactNode;
  children: ReactNode;
}) {
  return (
    <div className="statistics-layout">
      <StatisticsSubnavSelect current={current} />
      <header className="statistics-heading">
        <h2>{title}</h2>
        {description === undefined ? null : <p className="panel-hint">{description}</p>}
      </header>
      {toolbar}
      <div className="statistics-body">
        <aside className="statistics-sidebar">
          <StatisticsSubnav current={current} />
        </aside>
        <div className="statistics-content">{children}</div>
      </div>
    </div>
  );
}
