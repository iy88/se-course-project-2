import type { Core, EdgeSingular, Position } from "cytoscape";

export const CARD = { width: 192, height: 68 };
export const SECTION = { width: 182, height: 62 };

type Obstacle = Position & { halfWidth: number; halfHeight: number; corners: Position[] };
type Step = { point: Position; distance: number; estimate: number; bends: Position[] };

export function obstacle({ x, y }: Position, size = CARD): Obstacle {
  const halfWidth = size.width / 2 + 9,
    halfHeight = size.height / 2 + 9;
  const corners = [-1, 1].flatMap((i) =>
    [-1, 1].map((j) => ({ x: x + i * (halfWidth + 8), y: y + j * (halfHeight + 8) })),
  );
  return { x, y, halfWidth, halfHeight, corners };
}

export function side(a: Position, b: Position, p: Position) {
  return (b.x - a.x) * (p.y - a.y) - (b.y - a.y) * (p.x - a.x);
}

// Separating axes for a segment and a padded, axis-aligned card.
function intersects(a: Position, b: Position, p: Position, w: number, h: number) {
  const dx = Math.abs(b.x - a.x),
    dy = Math.abs(b.y - a.y);
  return (
    Math.abs(2 * p.x - a.x - b.x) < dx + 2 * w &&
    Math.abs(2 * p.y - a.y - b.y) < dy + 2 * h &&
    Math.abs(side(a, b, p)) < w * dy + h * dx
  );
}

const distance = (a: Position, b: Position) => Math.hypot(b.x - a.x, b.y - a.y);

function blocker(a: Position, b: Position, boxes: Obstacle[]) {
  let closest: Obstacle | undefined;
  for (const box of boxes) {
    if (box === a || box === b || !intersects(a, b, box, box.halfWidth, box.halfHeight)) continue;
    if (!closest || distance(a, box) < distance(a, closest)) closest = box;
  }
  return closest;
}

// Only expand corners of cards that actually obstruct a route. Bound work on dense graphs.
export function detour(a: Obstacle, b: Obstacle, boxes: Obstacle[]) {
  if (a.x > b.x || (a.x === b.x && a.y > b.y)) return findBends(b, a, boxes).reverse();
  return findBends(a, b, boxes);
}

function findBends(a: Obstacle, b: Obstacle, boxes: Obstacle[]) {
  const open: Step[] = [{ point: a, distance: 0, estimate: 0, bends: [] }];
  const costs = new Map<Position, number>();
  for (let i = 0; i < 32 && open.length; i++) {
    const step = open.sort((l, r) => r.estimate - l.estimate).pop()!;
    const box = blocker(step.point, b, boxes);
    if (!box) return step.bends;
    for (const point of box.corners) {
      const travelled = step.distance + distance(step.point, point) + 16;
      if (travelled >= (costs.get(point) ?? Infinity) || blocker(step.point, point, boxes))
        continue;
      costs.set(point, travelled);
      open.push({
        point,
        distance: travelled,
        estimate: travelled + distance(point, b),
        bends: [...step.bends, point],
      });
    }
  }
  return [];
}

function route(edge: EdgeSingular, a: Obstacle, b: Obstacle, boxes: Obstacle[]) {
  const dx = b.x - a.x,
    dy = b.y - a.y;
  const length = Math.hypot(dx, dy);
  const bends = length && detour(a, b, boxes);
  if (!bends || !bends.length) {
    edge.removeClass("routed");
    return;
  }
  // Cytoscape describes bends as a projection and signed offset from the center line.
  edge.data({
    weights: bends.map((p) => ((p.x - a.x) * dx + (p.y - a.y) * dy) / (length * length)),
    distances: bends.map((p) => side(a, b, p) / length),
  });
  edge.addClass("routed");
}

export function routeEdges(graph: Core) {
  const byId = new Map(
    graph
      .nodes()
      .map(
        (node) =>
          [
            node.id(),
            obstacle(node.position(), node.hasClass("section") ? SECTION : CARD),
          ] as const,
      ),
  );
  const boxes = [...byId.values()];
  graph.batch(() => {
    graph.edges().forEach((edge) => {
      const a = byId.get(edge.source().id()),
        b = byId.get(edge.target().id());
      if (a && b) route(edge, a, b, boxes);
    });
  });
}
