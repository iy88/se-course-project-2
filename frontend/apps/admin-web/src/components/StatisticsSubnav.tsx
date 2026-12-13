import { useId } from "react";
import { Link, useNavigate } from "@tanstack/react-router";

/** The five statistics destinations and what each one answers. */
export const statisticsSections = [
  { path: "/statistics", label: "概览", hint: "关键指标" },
  { path: "/statistics/learning", label: "学习", hint: "访问与活跃学生" },
  { path: "/statistics/objects", label: "对象", hint: "课程、节、资料" },
  { path: "/statistics/feedback", label: "纠错", hint: "阶段与趋势" },
  { path: "/statistics/model-usage", label: "模型用量", hint: "调用与 Token" },
] as const;

export type StatisticsSectionPath = (typeof statisticsSections)[number]["path"];

/**
 * The narrow left column of the statistics area. The current entry is marked from the section the
 * page belongs to, so a direct visit or a reload keeps the same highlight as a click.
 */
export function StatisticsSubnav({ current }: { current: StatisticsSectionPath }) {
  return (
    <nav className="statistics-subnav" aria-label="统计子页">
      <p className="statistics-subnav-heading">统计</p>
      <ul className="statistics-subnav-list">
        {statisticsSections.map((section) => (
          <li key={section.path}>
            <Link
              to={section.path}
              className="statistics-subnav-link"
              activeOptions={{ exact: true }}
              aria-current={section.path === current ? "page" : undefined}
            >
              <span className="statistics-subnav-label">{section.label}</span>
              <span className="statistics-subnav-hint">{section.hint}</span>
            </Link>
          </li>
        ))}
      </ul>
    </nav>
  );
}

/** The same destinations as one dropdown, so a narrow window keeps the sub-pages reachable. */
export function StatisticsSubnavSelect({ current }: { current: StatisticsSectionPath }) {
  const navigate = useNavigate();
  const id = useId();

  function go(next: string) {
    const section = statisticsSections.find((entry) => entry.path === next);
    if (section && section.path !== current) {
      void navigate({ to: section.path });
    }
  }

  return (
    <div className="statistics-subnav-select">
      <label className="field" htmlFor={id}>
        <span>统计子页</span>
        <select id={id} value={current} onChange={(event) => go(event.currentTarget.value)}>
          {statisticsSections.map((section) => (
            <option key={section.path} value={section.path}>
              {section.label}
            </option>
          ))}
        </select>
      </label>
    </div>
  );
}
