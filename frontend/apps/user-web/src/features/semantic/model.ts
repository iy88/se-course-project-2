import type { GraphScope, SemanticEdge, SemanticGraph, SemanticNode } from "./api";

export type Expansion = { scope: GraphScope; pages: SemanticGraph[] };

type GraphElements = { nodes: SemanticNode[]; edges: SemanticEdge[] };
const MAX_NODES = 200;
const MAX_EDGES = 1000;

export const courseKey = (courseId: string) => `COURSE:${courseId}`;
export const sectionKey = (courseId: string, sectionId: string) =>
  `SECTION:${courseId}:${sectionId}`;
export const edgeKey = (edge: SemanticEdge) => `${edge.edgeType}:${edge.source}:${edge.target}`;
export const groupKey = (node: SemanticNode) =>
  node.chapterId ? `${node.courseId}:${node.chapterId}` : node.courseId;

export function graphElements(root: SemanticGraph, expansions: Expansion[]): GraphElements {
  const nodes = new Map<string, SemanticNode>();
  const edges = new Map<string, SemanticEdge>();
  const pages = [root, ...expansions.flatMap(({ pages }) => pages)];
  for (const page of pages) {
    for (const node of page.nodes) nodes.set(node.nodeKey, node);
    for (const edge of page.edges) edges.set(edgeKey(edge), edge);
  }
  return {
    nodes: [...nodes.values()],
    edges: [...edges.values()].filter(
      ({ source, target }) => nodes.has(source) && nodes.has(target),
    ),
  };
}

export function graphWithinLimit({ nodes, edges }: GraphElements) {
  return nodes.length <= MAX_NODES && edges.length <= MAX_EDGES;
}

export const edgeLabels: Record<SemanticEdge["edgeType"], string> = {
  COURSE_SIMILARITY: "课程关联",
  SECTION_LOCAL_SIMILARITY: "同课关联",
  SECTION_CROSS_SIMILARITY: "跨课关联",
  COURSE_MEMBERSHIP: "结构归属",
};

export type Filters = { local: boolean; cross: boolean; strength: number };

export function filterEdges(edges: SemanticEdge[], filters: Filters) {
  return edges.filter((edge) => {
    if (edge.edgeType === "COURSE_MEMBERSHIP") return true;
    if (edge.edgeType === "SECTION_LOCAL_SIMILARITY" && !filters.local) return false;
    if (edge.edgeType !== "SECTION_LOCAL_SIMILARITY" && !filters.cross) return false;
    return (
      edge.similarity !== null &&
      edge.similarity !== undefined &&
      edge.similarity >= filters.strength
    );
  });
}
