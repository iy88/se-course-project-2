import { Link } from "@tanstack/react-router";

import { sessionIdentity, useSessionState } from "../session";

const workspaceTabs = [
  { id: "courses", label: "课程", to: "/teacher" },
  { id: "feedback", label: "反馈处理", to: "/teacher/feedback" },
  { id: "maintenance", label: "维护待办", to: "/teacher/maintenance" },
] as const;

/** Route-level tabs shared by the teacher workspace pages. */
export function TeacherWorkspaceTabs({ active }: { active: (typeof workspaceTabs)[number]["id"] }) {
  const identity = sessionIdentity(useSessionState());
  return (
    <nav className="tab-bar workspace-tabs" aria-label="教师工作区">
      {workspaceTabs
        .filter((tab) => tab.id !== "feedback" || identity?.accessLevel === "TEACHER")
        .map((tab) => (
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
