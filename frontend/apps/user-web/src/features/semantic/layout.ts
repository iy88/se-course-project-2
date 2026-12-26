import type { NetworkNode } from "./use-category-colors";
import type { Core, ElementDefinition, NodeSingular, Position } from "cytoscape";
import type { SemanticEdge } from "./api";
import { cardSize } from "./NetworkCards";
import { edgeKey } from "./model";
import { routeEdges } from "./edge-renderer";
import { arrange, expandedLayout, occupiedBy } from "./arrangement";

const EDGE_CLASS: Record<SemanticEdge["edgeType"], string> = {
  COURSE_SIMILARITY: "similar",
  SECTION_LOCAL_SIMILARITY: "local",
  SECTION_CROSS_SIMILARITY: "cross",
  COURSE_MEMBERSHIP: "membership",
};

function elementsFor(nodes: NetworkNode[], edges: SemanticEdge[]) {
  const definitions = new Map<string, ElementDefinition>();
  const palette = new Map(nodes.map((node) => [node.nodeKey, node.stroke]));
  for (const node of nodes) {
    definitions.set(node.nodeKey, {
      data: { id: node.nodeKey, label: node.title, ...cardSize(node) },
      classes: node.nodeType === "COURSE" ? "course" : "section",
    });
  }
  for (const edge of edges) {
    definitions.set(edgeKey(edge), {
      data: {
        id: edgeKey(edge),
        source: edge.source,
        target: edge.target,
        strength: edge.similarity ?? 0,
        color:
          palette.get(edge.source) === palette.get(edge.target)
            ? palette.get(edge.source)
            : "#88a6ca",
      },
      classes: EDGE_CLASS[edge.edgeType],
    });
  }
  return definitions;
}

// Stable tie breaks keep the hub and its neighbors independent of API row order.
function components(graph: Core) {
  const adjacency = new Map<string, Set<string>>();
  graph.nodes().forEach((node) => {
    adjacency.set(node.id(), new Set(node.neighborhood("node").map((n) => n.id())));
  });
  const degree = (id: string) => adjacency.get(id)?.size ?? 0;
  const keys = [...adjacency.keys()].sort().sort((a, b) => degree(b) - degree(a));
  const unseen = new Set(keys);
  const groups: string[][] = [];
  for (const root of keys) {
    if (!unseen.delete(root)) continue;
    const group = [root];
    for (const key of group) {
      const next = adjacency.get(key);
      for (const other of keys) {
        if (next?.has(other) && unseen.delete(other)) group.push(other);
      }
    }
    // Start at a leaf of each topic chain. A course membership link is not a topic link.
    const topicDegree = (id: string) =>
      degree(id) - Number(adjacency.get(id)?.has(root)) || keys.length;
    const pending = group.splice(1).sort((a, b) => topicDegree(a) - topicDegree(b));
    while (pending.length) {
      const last = adjacency.get(group[group.length - 1]);
      const index = group.length === 1 ? 0 : pending.findIndex((key) => last?.has(key));
      group.push(...pending.splice(Math.max(0, index), 1));
    }
    groups.push(group);
  }
  return groups.sort((a, b) => b.length - a.length);
}

function orbit(index: number, total: number): Position {
  if (index === 0) return { x: 0, y: 0 };
  if (total === 2) return { x: 316, y: 0 };
  let ring = 1,
    start = 1;
  while (index >= start + 7 * ring) start += 7 * ring++;
  const count = Math.min(total - start, 7 * ring);
  const angle =
    ((index - start) * 2 * Math.PI) / count + (count === 4 ? Math.PI / 4 : -Math.PI / 2);
  return {
    x: Math.cos(angle) * ring * (total < 7 ? 318 : 385),
    y: Math.sin(angle) * ring * 182,
  };
}

function compactPosition(index: number, total: number): Position {
  if (index === 0) return { x: 0, y: 0 };
  // Keep the first pair of neighbors together so their edge clears the central course.
  if (total === 4) return index === 3 ? { x: 0, y: 110 } : { x: index === 1 ? -130 : 130, y: -110 };
  const rows = Math.ceil((total - 1) / 2);
  const row = Math.min(index - 1, total - 1 - index);
  const single = index * 2 === total;
  return {
    x: single ? 0 : index * 2 < total ? 130 : -130,
    y: (row - Math.ceil(rows / 2) + (row >= Math.ceil(rows / 2) ? 1 : 0)) * (total <= 5 ? 110 : 98),
  };
}

function groupLayout(graph: Core, keys: string[], compact: boolean) {
  const position = compact && keys.length >= 2 && keys.length <= 10 ? compactPosition : orbit;
  const points = arrange(
    graph,
    keys,
    compact,
    keys.map((_, i) => position(i, keys.length)),
  );
  const xs = points.map((p) => p.x),
    ys = points.map((p) => p.y);
  const left = Math.min(...xs),
    top = Math.min(...ys);
  return {
    width: Math.max(...xs) - left + 282,
    height: Math.max(...ys) - top + 124,
    place(graph: Core, x: number, y: number) {
      keys.forEach((key, i) =>
        graph.getElementById(key).position({ x: x + points[i].x - left, y: y + points[i].y - top }),
      );
    },
  };
}

function expansionHub(graph: Core) {
  const courses = graph.nodes(".course").length;
  const sections = graph.nodes(".section").length;
  if (courses < 2 || courses > 10 || sections < 16 || sections > 36) return;
  const sources = graph.edges(".membership").sources();
  if (sources.length === 1 && sources[0].degree() < graph.edges().length) return sources[0].id();
}

export function layoutGraph(graph: Core) {
  const hub = expansionHub(graph);
  const groups = components(graph);
  const compact = graph.width() < 560;
  graph.nodes().removeClass("placed");
  if (hub) {
    const topics = groups.flat().filter((key) => graph.getElementById(key).hasClass("section"));
    graph.batch(() => expandedLayout(graph, hub, topics, compact));
  } else {
    packGroups(
      graph,
      groups.map((keys) => groupLayout(graph, keys, compact)),
    );
  }
  routeEdges(graph);
  fitGraph(graph);
}

function packGroups(graph: Core, groups: ReturnType<typeof groupLayout>[]) {
  const ratio = graph.width() / Math.max(1, graph.height());
  const area = groups.reduce((sum, g) => sum + g.width * g.height, 0);
  const rowWidth = Math.max(...groups.map((g) => g.width), Math.sqrt(area * ratio) * 1.12);
  const rows: (typeof groups)[] = [];
  let width = 0;
  for (const group of groups) {
    if (!rows.length || width + group.width > rowWidth) {
      rows.push([]);
      width = 0;
    }
    rows[rows.length - 1].push(group);
    width += group.width;
  }
  graph.batch(() => {
    let y = 0;
    for (const row of rows) {
      const height = Math.max(...row.map((g) => g.height));
      let x = -row.reduce((sum, g) => sum + g.width, 0) / 2;
      for (const group of row) {
        group.place(graph, x, y + (height - group.height) / 2);
        x += group.width;
      }
      y += height;
    }
  });
}

export function fitGraph(graph: Core) {
  if (graph.nodes().empty()) return;
  const bounds = graph.edges(".dense").nonempty() ? graph.nodes() : graph.elements();
  graph.fit(bounds, graph.width() < 560 ? 10 : 22);
  const limit = graph.nodes().length <= 5 ? 1.13 : 1.28;
  if (graph.zoom() > limit) graph.zoom(limit);
  graph.center(bounds);
  graph.scratch("fitZoom", graph.zoom());
}

export function settleNode(graph: Core, node: NodeSingular, previous: Position) {
  const hit = graph
    .nodes()
    .toArray()
    .some((other) => {
      if (other.id() === node.id()) return false;
      const x = Math.abs(other.position().x - node.position().x);
      const y = Math.abs(other.position().y - node.position().y);
      return (
        x < (other.width() + node.width()) / 2 + 12 && y < (other.height() + node.height()) / 2 + 12
      );
    });
  if (hit) {
    node.position(previous);
    return;
  }
  if (node.position().x === previous.x && node.position().y === previous.y) return;
  node.addClass("placed");
  routeEdges(graph);
}

// Add newly expanded nodes without disturbing dragged nodes or the expansion anchor.
function placeNew(graph: Core, added: string[], anchor: string | null) {
  const occupied = graph
    .nodes()
    .map((n) => n)
    .filter((n) => !added.includes(n.id()))
    .map((n) => n.position());
  const origin = (anchor && graph.getElementById(anchor).position()) || { x: 0, y: 0 };
  let slot = 0;
  for (const id of added) {
    let point: Position;
    do {
      const offset = orbit(++slot, Infinity);
      point = { x: origin.x + offset.x, y: origin.y + offset.y };
    } while (occupiedBy(occupied, point));
    occupied.push(point);
    graph.getElementById(id).position(point);
  }
}

export function syncElements(
  graph: Core,
  nodes: NetworkNode[],
  edges: SemanticEdge[],
  anchor: string | null,
) {
  const definitions = elementsFor(nodes, edges);
  const added: string[] = [];
  let resized = false;
  const changed = graph.elements().length !== definitions.size;
  const removed = graph.elements().filter((element) => !definitions.has(element.id()));
  graph.batch(() => {
    removed.remove();
    for (const [id, definition] of definitions) {
      const existing = graph.getElementById(id);
      if (existing.nonempty()) {
        const data = definition.data;
        if (existing.isNode() && existing.data("width") !== data.width) resized = true;
        if (Object.entries(data).some(([key, value]) => existing.data(key) !== value))
          existing.data(data);
        continue;
      }
      if (!definition.data.source) added.push(id);
      graph.add(definition);
    }
  });
  const resizing = added.length > 0 || removed.nodes().nonempty();
  const reflow =
    graph.nodes(".placed").empty() && (expansionHub(graph) || graph.nodes(".section").empty());
  if (added.length === nodes.length || (resizing && (!anchor || reflow))) layoutGraph(graph);
  else if (changed || removed.length || resized) {
    if (added.length) placeNew(graph, added.sort(), anchor);
    routeEdges(graph);
    if (added.length || removed.nodes().length) fitGraph(graph);
  }
}

export function markSelection(graph: Core, selection: string | null, hovered?: string) {
  graph.batch(() => {
    const active = hovered || selection;
    graph.elements().removeClass("faded chosen emphasis hovered");
    if (!active) return;
    const focus = graph.getElementById(active);
    if (focus.empty()) return;
    graph.elements().difference(focus.closedNeighborhood()).addClass("faded");
    focus.connectedEdges().addClass("emphasis");
    if (hovered) focus.addClass("hovered");
    if (selection) graph.getElementById(selection).removeClass("faded").addClass("chosen");
  });
}
