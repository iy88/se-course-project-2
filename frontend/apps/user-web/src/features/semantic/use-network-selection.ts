import { useCategoryColors } from "./use-category-colors";
import { courseHref } from "@project2/api-client";
import { useNavigate, useRouter } from "@tanstack/react-router";
import { useCallback, useMemo, useState } from "react";
import type { GraphScope, SemanticGraph, SemanticNode } from "./api";
import { filterEdges, graphElements, sectionKey, type Expansion, type Filters } from "./model";

export function useNetworkSelection(
  root: SemanticGraph,
  scope: GraphScope,
  filters: Filters,
  groups: Map<string, Expansion>,
  embedded: boolean,
) {
  const navigate = useNavigate();
  const router = useRouter();
  const seed =
    scope.courseId && scope.sectionId ? sectionKey(scope.courseId, scope.sectionId) : null;
  const [selection, setSelection] = useState(seed);
  const [focusNode, setFocusNode] = useState<{ key: string } | null>(seed ? { key: seed } : null);
  const graph = useMemo(() => graphElements(root, [...groups.values()]), [root, groups]);
  const visibleNodes = useCategoryColors(graph.nodes);
  const nodes = useMemo(
    () => new Map(visibleNodes.map((node) => [node.nodeKey, node])),
    [visibleNodes],
  );
  const strength = Math.max(root.minimumSimilarity, filters.strength);
  const edges = useMemo(
    () => filterEdges(graph.edges, { ...filters, strength }),
    [graph.edges, filters, strength],
  );
  const selected = selection ? nodes.get(selection) : undefined;

  function setScope(courseId?: string, sectionId?: string) {
    void navigate({ to: "/semantic-network", search: { courseId, sectionId } });
  }

  function pick(key: string) {
    setSelection(key);
    setFocusNode(null);
  }

  function locate(key: string) {
    pick(key);
    setFocusNode({ key });
  }

  function open(key: string) {
    const node = nodes.get(key);
    if (embedded && node?.nodeType === "COURSE" && node.courseId === scope.courseId) return;
    if (node) router.history.push(courseHref(node.courseId, node.sectionId ?? undefined));
  }

  function searchPick(node: SemanticNode) {
    if (nodes.has(node.nodeKey)) locate(node.nodeKey);
    else setScope(node.courseId, node.sectionId ?? undefined);
  }

  const close = useCallback(() => {
    setSelection(null);
    setFocusNode(null);
  }, []);

  return {
    visibleNodes,
    nodes,
    edges,
    selected,
    focusNode,
    pick,
    locate,
    open,
    searchPick,
    close,
  };
}
