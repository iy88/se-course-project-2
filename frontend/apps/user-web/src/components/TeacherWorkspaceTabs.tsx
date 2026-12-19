import { Link } from "@tanstack/react-router";

const workspaceTabs = [
  { id: "courses", label: "课程", to: "/teacher" },
  { id: "maintenance", label: "维护待办", to: "/teacher/maintenance" },
] as const;

/** Route-level tabs shared by the teacher workspace pages. */
export function TeacherWorkspaceTabs({ active }: { active: (typeof workspaceTabs)[number]["id"] }) {
  return (
    <nav className="tab-bar workspace-tabs" aria-label="教师工作区">
      {workspaceTabs.map((tab) => (
        <Link
          key={tab.id}
          to={tab.to}
          className={tab.id === active ? "tab-button is-active" : "tab-button"}
          aria-current={tab.id === active ? "page" : undefined}
        >
          {tab.label}
        </Link>
      ))}
    </nav>
  );
}
