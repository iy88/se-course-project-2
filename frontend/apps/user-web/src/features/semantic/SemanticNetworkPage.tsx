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
    <NetworkReader
      key={`${identity.accountId}:${identity.session.issuedAt}:${search.courseId ?? ""}:${search.sectionId ?? ""}`}
      scope={{ ...search, includeCrossCourse: Boolean(search.sectionId) }}
      identity={identity}
    />
  ) : null;
}

function NetworkReader({ scope, identity }: { scope: GraphScope; identity: Identity }) {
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
      <section className="page semantic-page">
        <header className="page-head">
          <h1>知识网络</h1>
        </header>
        <div className="semantic-standalone" role="alert">
          <div className="back-heading">
            <NetworkBackLink courseId={inaccessible ? undefined : scope.courseId} />
            <h2>{inaccessible ? "无法访问此知识网络" : "暂时无法读取知识网络"}</h2>
          </div>
          <p>{inaccessible ? "该课程或章节当前不可访问。" : "请重试，或返回课程继续学习。"}</p>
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
      </section>
    );
  }

  return (
    <section className="page semantic-page">
      <header className="page-head">
        <h1>知识网络</h1>
      </header>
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
          root={query.data}
          scope={scope}
          identity={identity}
          refresh={(changed) => void refresh(changed)}
        />
      )}
    </section>
  );
}
