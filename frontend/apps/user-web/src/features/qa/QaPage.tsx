import { Link } from "@tanstack/react-router";
import { useMemo } from "react";
import { LoadingScreen } from "../../components/StatusPanel";
import { sessionIdentity, useSessionState } from "../../session";
import { isUuid } from "./api";
import { QaWorkspace, type QaWorkspaceProps } from "./QaWorkspace";
import type { QaCreateSessionRequest } from "./types";
import "./qa.css";

export type QaRouteSearch = {
  courseId?: string;
  sectionId?: string;
  materialVersionId?: string;
};

export function buildInitialOrigin(search: QaRouteSearch): QaCreateSessionRequest {
  const courseId = isUuid(search.courseId) ? search.courseId : undefined;
  const sectionId = isUuid(search.sectionId) ? search.sectionId : undefined;
  const materialVersionId = isUuid(search.materialVersionId) ? search.materialVersionId : undefined;
  if (materialVersionId) {
    return {
      origin: "MATERIAL",
      materialVersionId,
      ...(courseId ? { courseId } : {}),
    };
  }
  if (courseId && sectionId) {
    return { origin: "SECTION", courseId, sectionId };
  }
  if (courseId) {
    return { origin: "COURSE", courseId };
  }
  return { origin: "DIRECT" };
}

export function QaPage({
  sessionId,
  search,
  components,
}: {
  sessionId: string | null;
  search: QaRouteSearch;
  components?: QaWorkspaceProps["components"];
}) {
  const identity = sessionIdentity(useSessionState());
  const initialOrigin = useMemo(
    () => buildInitialOrigin(search),
    [search.courseId, search.sectionId, search.materialVersionId],
  );
  if (!identity) {
    return <LoadingScreen label="正在确认登录状态…" />;
  }
  if (sessionId !== null && !isUuid(sessionId)) {
    return (
      <section className="page">
        <header className="page-head">
          <h1>会话不存在</h1>
          <p className="lead">该问答会话地址无效，或会话已不可见。</p>
        </header>
        <div className="actions">
          <Link to="/qa" search={{}} className="button button-sm">
            新建问答
          </Link>
        </div>
      </section>
    );
  }
  return (
    <QaWorkspace
      key={sessionId ?? "new"}
      identity={identity}
      initialSessionId={sessionId}
      initialOrigin={initialOrigin}
      components={components}
    />
  );
}
