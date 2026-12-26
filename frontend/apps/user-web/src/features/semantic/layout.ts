import type { NetworkNode } from "./use-category-colors";
import type { Core, ElementDefinition, NodeSingular, Position } from "cytoscape";
import type { SemanticEdge } from "./api";
import { edgeKey } from "./model";
import { routeEdges } from "./routing";
import { arrange } from "./arrangement";

const EDGE_CLASS: Record<SemanticEdge["edgeType"], string> = {
  COURSE_SIMILARITY: "similar",
  SECTION_LOCAL_SIMILARITY: "local",
  SECTION_CROSS_SIMILARITY: "cross",
  COURSE_MEMBERSHIP: "membership",
};

// Keep the label inside the hit target. The list and inspector retain the full title.
function label(title: string) {
  const chars = Array.from(title.trim());
  if (chars.reduce((width, char) => width + (/[ -~]/u.test(char) ? 0.55 : 1), 0) <= 10.4)
    return title;
  if (chars.length <= 18 && typeof Intl.Segmenter === "function") {
    const splitAt = [...new Intl.Segmenter("zh", { granularity: "word" }).segment(title)]
      .map((part) => part.index)
      .filter(
        (i) => i >= title.length - 10 && i <= 10 && i > 0 && !/[：，、。！？]/u.test(title[i]),
      )
      .sort((a, b) => Math.abs(a - title.length / 2) - Math.abs(b - title.length / 2))[0];
    if (splitAt) return title.slice(0, splitAt).trimEnd() + "\n" + title.slice(splitAt).trimStart();
  }
  const middle = Math.min(10, Math.ceil(chars.length / 2));
  const split = middle < 10 && /[：，、。！？]/u.test(chars[middle]) ? middle + 1 : middle;
  return (
    chars.slice(0, split).join("").trimEnd() +
    "\n" +
    chars
      .slice(split, chars.length > 20 ? 19 : 20)
      .join("")
      .trimStart() +
    (chars.length > 20 ? "…" : "")
  );
}

function elementsFor(nodes: NetworkNode[], edges: SemanticEdge[]) {
  const definitions = new Map<string, ElementDefinition>();
  for (const node of nodes) {
    definitions.set(node.nodeKey, {
      data: { id: node.nodeKey, label: label(node.title), fill: node.fill, stroke: node.stroke },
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
    x: Math.cos(angle) * ring * (total < 7 ? 290 : 336),
    y: Math.sin(angle) * ring * 158,
  };
}

function compactPosition(index: number, total: number): Position {
  if (index === 0) return { x: 0, y: 0 };
  // Keep the first pair of neighbors together so their edge clears the central course.
  if (total === 4) return index === 3 ? { x: 0, y: 110 } : { x: index === 1 ? -104 : 104, y: -110 };
  const rows = Math.ceil((total - 1) / 2);
  const row = Math.min(index - 1, total - 1 - index);
  const single = index * 2 === total;
  return {
    x: single ? 0 : index * 2 < total ? 104 : -104,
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
    width: Math.max(...xs) - left + 248,
    height: Math.max(...ys) - top + 118,
    place(graph: Core, x: number, y: number) {
      keys.forEach((key, i) =>
        graph.getElementById(key).position({ x: x + points[i].x - left, y: y + points[i].y - top }),
      );
    },
  };
}

export function layoutGraph(graph: Core) {
  const groups = components(graph).map((keys) => groupLayout(graph, keys, graph.width() < 560));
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
  routeEdges(graph);
  fitGraph(graph);
}

export function fitGraph(graph: Core) {
  if (graph.nodes().empty()) return;
  graph.fit(graph.elements(), graph.width() < 560 ? 10 : 22);
  const limit = graph.nodes().length <= 5 ? 1.13 : 1.28;
  if (graph.zoom() > limit) graph.zoom(limit);
  graph.center();
}

function occupiedBy(positions: Position[], point: Position) {
  return positions.some((p) => Math.abs(p.x - point.x) < 210 && Math.abs(p.y - point.y) < 92);
}

export function settleNode(graph: Core, node: NodeSingular, previous: Position) {
  const occupied = graph
    .nodes()
    .map((n) => n)
    .filter((n) => n.id() !== node.id())
    .map((n) => n.position());
  if (occupiedBy(occupied, node.position())) node.position(previous);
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
  const changed = graph.elements().length !== definitions.size;
  const removed = graph.elements().filter((element) => !definitions.has(element.id()));
  graph.batch(() => {
    removed.remove();
    for (const [id, definition] of definitions) {
      const existing = graph.getElementById(id);
      if (existing.nonempty()) {
        existing.data(definition.data);
        continue;
      }
      if (!definition.data.source) added.push(id);
      graph.add(definition);
    }
  });
  if (added.length === nodes.length || (!anchor && (added.length || removed.nodes().length)))
    layoutGraph(graph);
  else if (changed || removed.length) {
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
