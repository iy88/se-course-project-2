import type { Core, CoseLayoutOptions, ElementDefinition, Position } from "cytoscape";
import type { SemanticEdge, SemanticNode } from "./api";
import { edgeKey, groupKey } from "./model";

const EDGE_CLASS: Record<SemanticEdge["edgeType"], string> = {
  COURSE_SIMILARITY: "cross",
  SECTION_LOCAL_SIMILARITY: "local",
  SECTION_CROSS_SIMILARITY: "cross",
  COURSE_MEMBERSHIP: "membership",
};

const nodeColors = [
  ["#edf6ff", "#2f6ca0"],
  ["#e7f7f5", "#307779"],
  ["#eef0ff", "#5669a3"],
  ["#f1f7ff", "#466c9c"],
];
const avatarCache = new Map<string, string>();

function courseAppearance(title: string) {
  const glyph = [...title][0] ?? "课";
  const [fill, stroke] = nodeColors[(glyph.codePointAt(0) ?? 0) % nodeColors.length];
  const cached = avatarCache.get(glyph);
  if (cached) return { avatar: cached, fill, stroke };
  const canvas = document.createElement("canvas");
  canvas.width = 72;
  canvas.height = 72;
  const brush = canvas.getContext("2d");
  if (!brush) return { fill, stroke };
  brush.fillStyle = stroke;
  brush.font = "700 39px system-ui, sans-serif";
  brush.textAlign = "center";
  brush.textBaseline = "middle";
  brush.fillText(glyph, 36, 38);
  const avatar = canvas.toDataURL();
  if (avatarCache.size < 128) avatarCache.set(glyph, avatar);
  return { avatar, fill, stroke };
}

function elementsFor(nodes: SemanticNode[], edges: SemanticEdge[]) {
  const definitions = new Map<string, ElementDefinition>();
  for (const node of nodes) {
    const parent = node.chapterId ? `chapter:${groupKey(node)}` : undefined;
    if (parent && !definitions.has(parent)) {
      definitions.set(parent, {
        data: { id: parent, label: node.chapterTitle ?? "章节" },
        classes: "chapter",
        grabbable: false,
      });
    }
    const course = node.nodeType === "COURSE";
    definitions.set(node.nodeKey, {
      data: {
        id: node.nodeKey,
        label: node.title,
        parent,
        ...(course ? courseAppearance(node.title) : {}),
      },
      classes: course ? "course" : "section",
    });
  }
  for (const edge of edges) {
    definitions.set(edgeKey(edge), {
      data: {
        id: edgeKey(edge),
        source: edge.source,
        target: edge.target,
        strength: edge.similarity ?? 0,
      },
      classes: EDGE_CLASS[edge.edgeType],
    });
  }
  return definitions;
}

function coseOptions(graph: Core, randomize: boolean): CoseLayoutOptions {
  const compact = graph.width() < 560;
  return {
    name: "cose",
    animate: false,
    fit: false,
    randomize,
    nodeDimensionsIncludeLabels: true,
    nodeOverlap: compact ? 16 : 24,
    nodeRepulsion: compact ? 1200 : 2200,
    idealEdgeLength: compact ? 75 : 115,
    componentSpacing: compact ? 44 : 92,
    gravity: 0.26,
    boundingBox:
      randomize && !compact && !graph.nodes(".chapter").length
        ? { x1: 0, y1: 0, w: graph.width() - 100, h: graph.height() - 90 }
        : undefined,
  };
}

export function layoutGraph(graph: Core) {
  graph.layout(coseOptions(graph, true)).run();
  fitGraph(graph);
}

export function fitGraph(graph: Core) {
  if (graph.nodes().empty()) return;
  const compact = graph.width() < 560;
  graph.fit(graph.elements(), compact ? 17 : 58);
  if (graph.zoom() > 1.12) graph.zoom(1.12);
  graph.center();
}

function viewportCenter(graph: Core): Position {
  const { x, y } = graph.pan();
  return {
    x: (graph.width() / 2 - x) / graph.zoom(),
    y: (graph.height() / 2 - y) / graph.zoom(),
  };
}

export function syncElements(
  graph: Core,
  nodes: SemanticNode[],
  edges: SemanticEdge[],
  anchor: string | null,
) {
  const pinned = graph.nodes().not(".chapter");
  const first = pinned.empty();
  const anchorNode = anchor ? graph.getElementById(anchor) : null;
  const center = anchorNode?.nonempty() ? anchorNode.position() : viewportCenter(graph);
  const definitions = elementsFor(nodes, edges);
  let added = 0;
  graph.batch(() => {
    graph
      .elements()
      .filter((element) => !definitions.has(element.id()))
      .remove();
    for (const [id, definition] of definitions) {
      const existing = graph.getElementById(id);
      if (existing.nonempty()) {
        existing.data(definition.data);
        continue;
      }
      if (definition.data.source || definition.classes === "chapter") {
        graph.add(definition);
        continue;
      }
      // Keep existing nodes stationary and place incoming nodes around the expansion anchor.
      const angle = added * 2.399963;
      const radius = 73 + 46 * Math.sqrt(added++);
      graph.add({
        ...definition,
        position: {
          x: center.x + radius * Math.cos(angle),
          y: center.y + radius * Math.sin(angle),
        },
      });
    }
  });
  if (first && nodes.length) {
    layoutGraph(graph);
  } else if (added) {
    // Existing leaves stay put while CoSE settles the newly added chapter groups.
    const retained = pinned.filter((node) => !node.removed());
    retained.lock();
    graph.layout(coseOptions(graph, false)).run();
    retained.unlock();
    fitGraph(graph);
  }
}

export function markSelection(graph: Core, selection: string | null) {
  graph.batch(() => {
    const selected = selection ? graph.getElementById(selection) : null;
    graph.elements().removeClass("faded chosen emphasis");
    if (!selected?.nonempty()) return;
    graph.elements().difference(selected.closedNeighborhood()).not(".chapter").addClass("faded");
    selected.addClass("chosen");
    selected.connectedEdges().addClass("emphasis");
  });
}
