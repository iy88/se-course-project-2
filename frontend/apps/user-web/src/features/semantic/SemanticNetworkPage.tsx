import { ApiError } from "@project2/api-client";
import { useQuery } from "@tanstack/react-query";
import { getRouteApi } from "@tanstack/react-router";
import { useState } from "react";
import { protectedQueryKey, type Identity } from "../../identity";
import { sessionIdentity, useSessionState } from "../../session";
import { readGraph, type GraphScope } from "./api";
import { NetworkBackLink } from "./NetworkBackLink";
import { NetworkWorkspace } from "./NetworkWorkspace";
import "./network.css";

const route = getRouteApi("/semantic-network");

export default function SemanticNetworkPage() {
  const search = route.useSearch();
  const identity = sessionIdentity(useSessionState());
  return identity ? (
    <section className="semantic-page semantic-standalone-page">
      <header className="semantic-heading">
        <h1>{search.courseId ? "章节网络" : "课程网络"}</h1>
      </header>
      <NetworkReader
        key={`${identity.accountId}:${identity.session.issuedAt}:${search.courseId ?? ""}:${search.sectionId ?? ""}`}
        scope={{ ...search, includeCrossCourse: Boolean(search.sectionId) }}
        identity={identity}
      />
    </section>
  ) : null;
}

export type EmbeddedCourse = { entrySectionId?: string };

export function ChapterNetwork({
  courseId,
  entrySectionId,
}: { courseId: string } & EmbeddedCourse) {
  const identity = sessionIdentity(useSessionState());
  return identity ? (
    <section className="semantic-page semantic-inline" aria-label="章节网络">
      <header className="semantic-heading">
        <h2>章节网络</h2>
      </header>
      <NetworkReader
        key={`${identity.accountId}:${identity.session.issuedAt}:${courseId}`}
        identity={identity}
        scope={{ courseId, includeCrossCourse: false }}
        embedded={{ entrySectionId }}
      />
    </section>
  ) : null;
}

function NetworkReader({
  scope,
  identity,
  embedded,
}: {
  scope: GraphScope;
  identity: Identity;
  embedded?: EmbeddedCourse;
}) {
  const [notice, setNotice] = useState("");
  const [reloading, setReloading] = useState(false);
  const [resetVersion, setResetVersion] = useState(0);
  const query = useQuery({
    queryKey: protectedQueryKey(identity, "network", scope),
    queryFn: ({ signal }) => readGraph(scope, signal),
    retry: false,
    staleTime: 0,
    refetchOnWindowFocus: false,
  });

  async function refresh(changed: boolean) {
    setNotice(
      changed ? "知识网络结果已更新，正在重新读取。" : "课程或章节的访问权限已变化，正在重新读取。",
    );
    setReloading(true);
    const result = await query.refetch();
    setReloading(false);
    setResetVersion((value) => value + 1);
    if (result.isSuccess) {
      setNotice(changed ? "已切换到更新后的知识网络。" : "已重新读取可访问的课程与章节。");
    }
  }

  if (query.isError && !reloading) {
    const inaccessible =
      query.error instanceof ApiError && [403, 404].includes(query.error.status ?? 0);
    return (
      <div className="semantic-standalone" role="alert">
        <div className="back-heading">
          {!embedded && <NetworkBackLink courseId={inaccessible ? undefined : scope.courseId} />}
          <h2>{inaccessible ? "无法访问此知识网络" : "暂时无法读取知识网络"}</h2>
        </div>
        <p>
          {inaccessible
            ? "该课程或章节当前不可访问。"
            : embedded
              ? "可继续阅读本课。"
              : "请重试，或返回课程继续学习。"}
        </p>
        {!inaccessible ? (
          <div className="semantic-detail-actions">
            <button
              type="button"
              className="button button-secondary"
              disabled={query.isFetching}
              onClick={() => void query.refetch()}
            >
              重试知识网络
            </button>
          </div>
        ) : null}
      </div>
    );
  }

  return (
    <>
      {notice ? (
        <p className="semantic-notice" role="status">
          {notice}
        </p>
      ) : null}
      {!query.data || reloading ? (
        <div className="semantic-standalone" role="status">
          正在读取知识网络…
        </div>
      ) : (
        <NetworkWorkspace
          key={`${query.dataUpdatedAt}:${resetVersion}`}
          embedded={embedded}
          root={query.data}
          scope={scope}
          identity={identity}
          refresh={(changed) => void refresh(changed)}
        />
      )}
    </>
  );
}
