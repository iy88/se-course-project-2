import { LibraryPreview } from "../features/library/Library";
import { Link } from "@tanstack/react-router";
import type { ReactNode } from "react";
import { canUse } from "../identity";
import { sessionIdentity, useSessionState } from "../session";
import { Recommendations } from "../features/semantic/Recommendations";
import { PersonalLearning } from "../components/PersonalLearning";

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
      <PersonalLearning
        key={`${current.accountId}:${current.session.issuedAt}`}
        identity={current}
        recommendation={<Recommendations identity={current} />}
      />
      <LibraryPreview identity={current} />
      {discovery}
      {canUse(current, "teacher") ? (
        <Link to="/teacher" className="link-button">
          进入教师工作区
        </Link>
      ) : null}
    </section>
  );
}
