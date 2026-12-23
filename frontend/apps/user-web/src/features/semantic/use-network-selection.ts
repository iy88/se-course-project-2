import { courseHref } from "@project2/api-client";
import { useNavigate, useRouter } from "@tanstack/react-router";
import { useCallback, useMemo, useState } from "react";
import type { GraphScope, SemanticGraph, SemanticNode } from "./api";
import {
  courseKey,
  filterEdges,
  graphElements,
  sectionKey,
  type Expansion,
  type Filters,
} from "./model";

function initialSelection({ courseId, sectionId }: GraphScope) {
  if (!courseId) return null;
  return sectionId ? sectionKey(courseId, sectionId) : courseKey(courseId);
}

export function useNetworkSelection(
  root: SemanticGraph,
  scope: GraphScope,
  filters: Filters,
  groups: Map<string, Expansion>,
) {
  const navigate = useNavigate();
  const router = useRouter();
  const [resetKey, setResetKey] = useState(0);
  const seed = initialSelection(scope);
  const [selection, setSelection] = useState(seed);
  const [focusNode, setFocusNode] = useState<{ key: string } | null>(seed ? { key: seed } : null);
  const [detailOpen, setDetailOpen] = useState(Boolean(scope.sectionId));
  const graph = useMemo(() => graphElements(root, [...groups.values()]), [root, groups]);
  const nodes = useMemo(
    () => new Map(graph.nodes.map((node) => [node.nodeKey, node])),
    [graph.nodes],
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
    setDetailOpen(true);
  }

  function locate(key: string) {
    pick(key);
    setFocusNode({ key });
  }

  function open(key: string) {
    const node = nodes.get(key);
    if (node) router.history.push(courseHref(node.courseId, node.sectionId ?? undefined));
  }

  function searchPick(node: SemanticNode) {
    if (nodes.has(node.nodeKey)) locate(node.nodeKey);
    else setScope(node.courseId, node.sectionId ?? undefined);
  }

  const close = useCallback(() => {
    setSelection(null);
    setFocusNode(null);
    setDetailOpen(false);
  }, []);

  function reset() {
    setSelection(seed);
    setFocusNode(seed ? { key: seed } : null);
    setDetailOpen(false);
    setResetKey((value) => value + 1);
  }

  return {
    visibleNodes: graph.nodes,
    nodes,
    edges,
    selected,
    focusNode,
    detailOpen,
    resetKey,
    setScope,
    pick,
    locate,
    open,
    searchPick,
    close,
    reset,
  };
}
