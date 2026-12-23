import { ApiError } from "@project2/api-client";
import { useQueryClient } from "@tanstack/react-query";
import { useEffect, useRef, useState } from "react";
import { protectedQueryKey, type Identity } from "../../identity";
import { readGraph, type GraphScope, type SemanticGraph } from "./api";
import { graphElements, graphWithinLimit, type Expansion } from "./model";

function cursorFor(root: SemanticGraph, key: string, group?: Expansion) {
  if (group) return group.pages.at(-1)?.nextCursor;
  return key === "root" ? root.nextCursor : null;
}

function requiresRefresh(error: unknown) {
  if (!(error instanceof ApiError)) return;
  if (error.status === 409) return true;
  if (error.status === 403 || error.status === 404) return false;
}

type Notice = { message: string; retry?: () => void };

export function useExpansions(
  identity: Identity,
  root: SemanticGraph,
  refresh: (changed: boolean) => void,
) {
  const client = useQueryClient();
  const [groups, setGroups] = useState<Map<string, Expansion>>(new Map());
  const [busy, setBusy] = useState(false);
  const [notice, setNotice] = useState<Notice | null>(null);
  const active = useRef<AbortController | null>(null);

  useEffect(() => () => active.current?.abort(), []);

  function collapse(key: string) {
    setGroups((current) => {
      const next = new Map(current);
      next.delete(key);
      return next;
    });
    setNotice(null);
  }

  async function load(key: string, scope: GraphScope, append = false) {
    if (active.current || !root.projectionId) return;
    const current = groups.get(key);
    const cursor = append ? cursorFor(root, key, current) : undefined;
    if (append && !cursor) return;
    const request = { ...scope, projectionId: root.projectionId, cursor };
    const abort = new AbortController();
    active.current = abort;
    setBusy(true);
    setNotice(null);
    const queryKey = protectedQueryKey(identity, "network-expansion", request);
    try {
      const page = await client.fetchQuery({
        queryKey,
        queryFn: ({ signal }) => readGraph(request, AbortSignal.any([abort.signal, signal])),
        retry: false,
        gcTime: 0,
      });
      if (abort.signal.aborted) return;
      if (page.projectionId !== root.projectionId) {
        refresh(true);
        return;
      }

      const next = new Map(groups);
      next.set(key, { scope, pages: [...(append ? (current?.pages ?? []) : []), page] });
      if (graphWithinLimit(graphElements(root, [...next.values()]))) {
        setGroups(next);
      } else {
        setNotice({ message: "已达到画布容量。请收起已展开内容，或缩小课程范围。" });
      }
    } catch (error) {
      if (abort.signal.aborted) return;
      const changed = requiresRefresh(error);
      if (changed !== undefined) {
        refresh(changed);
        return;
      }
      setNotice({
        message: "无法加载更多关联。",
        retry: () => void load(key, scope, append),
      });
    } finally {
      if (!abort.signal.aborted) {
        active.current = null;
        setBusy(false);
      }
    }
  }

  function reset() {
    active.current?.abort();
    active.current = null;
    setBusy(false);
    setNotice(null);
    setGroups(new Map());
  }

  return { groups, busy, notice, load, collapse, reset };
}
