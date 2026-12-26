import { useMemo } from "react";
import { qaCreateSessionRequest, type QaRouteSearch } from "@project2/api-client";
import { LoadingScreen } from "../../components/StatusPanel";
import { sessionIdentity, useSessionState } from "../../session";
import { isUuid } from "./api";
import { QaWorkspace, type QaWorkspaceProps } from "./QaWorkspace";
import type { QaCreateSessionRequest } from "./types";
import "./qa.css";

export type { QaRouteSearch };

export function buildInitialOrigin(search: QaRouteSearch): QaCreateSessionRequest {
  return qaCreateSessionRequest(search);
}

export function QaPage({
  sessionId,
  search,
  components,
}: {
  sessionId: string | null;
  search: QaRouteSearch;
  components: QaWorkspaceProps["components"];
}) {
  const identity = sessionIdentity(useSessionState());
  const initialOrigin = useMemo(() => {
    try {
      return buildInitialOrigin(search);
    } catch {
      return undefined;
    }
  }, [
    search.courseId,
    search.sectionId,
    search.materialVersionId,
    search.practiceVersionId,
    search.questionIndex,
  ]);
  if (!identity) {
    return <LoadingScreen label="正在确认登录状态…" />;
  }
  if (sessionId !== null ? !isUuid(sessionId) : !initialOrigin) {
    return (
      <section className="page">
        <header className="page-head">
          <h1>会话不存在</h1>
          <p className="lead">该问答会话地址无效，或会话已不可见。</p>
        </header>
        <div className="actions">
          <a href="/qa" className="button button-sm">
            新建问答
          </a>
        </div>
      </section>
    );
  }
  return (
    <QaWorkspace
      key={sessionId ?? JSON.stringify(search)}
      identity={identity}
      initialSessionId={sessionId}
      initialOrigin={initialOrigin}
      components={components}
    />
  );
}
