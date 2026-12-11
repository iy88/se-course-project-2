import { Link } from "@tanstack/react-router";
import type { ReactNode } from "react";
import { canUse } from "../identity";
import { sessionIdentity, useSessionState } from "../session";

export function DashboardPage({ discovery }: { discovery?: ReactNode }) {
  const current = sessionIdentity(useSessionState());
  if (!current) {
    return null;
  }

  return (
    <section className="page">
      <header className="page-head">
        <h1>学习空间</h1>
      </header>
      <section className="panel" aria-labelledby="learning-heading">
        <h2 id="learning-heading">我的学习</h2>
        <p className="muted">暂无学习记录。</p>
      </section>
      {discovery}
      {canUse(current, "teacher") ? (
        <Link to="/teacher" className="link-button">
          进入教师工作区
        </Link>
      ) : null}
    </section>
  );
}
