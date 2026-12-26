import type { Core, EdgeSingular, Position } from "cytoscape";
import {
  courseArc,
  detour,
  membershipPath,
  obstacle,
  separate,
  side,
  touches,
  type Obstacle,
} from "./routing";

type Cards = Map<string, Obstacle>;
type Paths = WeakMap<EdgeSingular, Position[]>;
type Drawing = { cards: Cards; paths: Paths; frame?: number };
type Diagram = {
  cards: Cards;
  boxes: Obstacle[];
  center: Position;
  used: Set<Position>;
  paths: Paths;
  dense: boolean;
};

const drawings = new WeakMap<Core, Drawing>();

function cardBounds(graph: Core): Cards {
  return new Map(
    graph
      .nodes()
      .map(
        (node) =>
          [
            node.id(),
            obstacle(node.position(), { width: node.data("width"), height: node.data("height") }),
          ] as const,
      ),
  );
}

function movedCards(previous: Cards, next: Cards) {
  if (previous.size !== next.size) return;
  const changes: Obstacle[] = [];
  for (const [id, box] of next) {
    const old = previous.get(id);
    if (!old || old.halfWidth !== box.halfWidth || old.halfHeight !== box.halfHeight) return;
    if (old.x !== box.x || old.y !== box.y) {
      if (changes.length) return;
      changes.push(old, box);
    }
  }
  return changes;
}

function drawPath(edge: EdgeSingular, a: Position, b: Position, bends: Position[]) {
  edge.removeClass("arc");
  if (!bends.length) {
    edge.removeClass("routed");
    return;
  }
  const dx = b.x - a.x,
    dy = b.y - a.y;
  const length = Math.hypot(dx, dy);
  // Cytoscape describes bends as a projection and signed offset from the center line.
  edge.data({
    weights: bends.map((p) => ((p.x - a.x) * dx + (p.y - a.y) * dy) / (length * length)),
    distances: bends.map((p) => side(a, b, p) / length),
  });
  edge.addClass("routed");
}

function drawEdge(edge: EdgeSingular, { cards, boxes, center, used, paths, dense }: Diagram) {
  const a = cards.get(edge.data("source"))!;
  const b = cards.get(edge.data("target"))!;
  if (!dense && edge.hasClass("similar")) {
    const arc = courseArc(a, b, boxes, center);
    if (arc !== undefined) {
      edge.data("curve", [arc]);
      edge.removeClass("routed").addClass("arc");
      return;
    }
  }
  const path = (edge.hasClass("membership") ? membershipPath : detour)(a, b, boxes);
  if (!path || (a.x === b.x && a.y === b.y)) {
    edge.addClass("unrouted");
    return;
  }
  if (dense) paths.set(edge, [a, ...path, b]);
  drawPath(edge, a, b, dense ? path : separate(path, a, b, boxes, used));
}

export function cancelRouting(graph: Core) {
  const drawing = drawings.get(graph);
  if (drawing?.frame !== undefined) cancelAnimationFrame(drawing.frame);
  drawings.delete(graph);
}

export function routeEdges(graph: Core) {
  const previous = drawings.get(graph);
  cancelRouting(graph);
  const cards = cardBounds(graph);
  const boxes = [...cards.values()];
  const edges = graph.edges();
  const dense = edges.length > 100;
  const changes = dense && previous ? movedCards(previous.cards, cards) : undefined;
  const paths: Paths = changes && previous ? previous.paths : new WeakMap();
  const drawing: Drawing = { cards, paths };
  if (dense) drawings.set(graph, drawing);
  const center = { x: 0, y: 0 };
  for (const box of boxes) {
    center.x += box.x / boxes.length;
    center.y += box.y / boxes.length;
  }
  const diagram = { cards, boxes, center, used: new Set<Position>(), paths, dense };
  const queue = edges.filter((edge) => {
    const path = paths.get(edge);
    if (path && !changes?.some((box) => touches(path, box))) return false;
    paths.delete(edge);
    return true;
  });
  graph.batch(() => {
    edges.toggleClass("dense", dense);
    queue.removeClass("unrouted").toggleClass("pending", dense);
  });

  // Commit only checked routes. Filters, a new drag or unmount cancel any unfinished slices.
  let index = 0;
  function paint() {
    const deadline = performance.now() + 5;
    graph.batch(() => {
      while (index < queue.length) {
        const edge = queue[index++];
        drawEdge(edge, diagram);
        if (dense) edge.removeClass("pending");
        if (dense && performance.now() >= deadline) break;
      }
    });
    if (index < queue.length) drawing.frame = requestAnimationFrame(paint);
    else {
      drawing.frame = undefined;
      graph.emit("routesready");
    }
  }
  if (dense && queue.length) drawing.frame = requestAnimationFrame(paint);
  else paint();
}
