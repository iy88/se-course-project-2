import type { Core, EdgeSingular, Position } from "cytoscape";

export const CARD = { width: 250, height: 76 };
export const SECTION = { width: 186, height: 59 };

type Obstacle = Position & { halfWidth: number; halfHeight: number; corners: Position[] };
type Step = {
  point: Position;
  card: Obstacle;
  distance: number;
  estimate: number;
  bends: Position[];
};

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
  const open: Step[] = [{ point: a, card: a, distance: 0, estimate: 0, bends: [] }];
  const costs = new Map<Position, number>();
  for (let i = 0; i < 128 && open.length; i++) {
    const step = open.sort((l, r) => r.estimate - l.estimate).pop()!;
    if (step.distance > (costs.get(step.point) ?? Infinity)) continue;
    const box = blocker(step.point, b, boxes);
    if (!box) return step.bends;
    // Leaving via a different corner of the current card can open a blocked corridor.
    for (const card of box === step.card ? [box] : [box, step.card]) {
      for (const point of card.corners) {
        const travelled = step.distance + distance(step.point, point) + 16;
        if (travelled >= (costs.get(point) ?? Infinity) || blocker(step.point, point, boxes))
          continue;
        costs.set(point, travelled);
        open.push({
          point,
          card,
          distance: travelled,
          estimate: travelled + 1.25 * distance(point, b),
          bends: [...step.bends, point],
        });
      }
    }
  }
  return [];
}

// Approach the near face of a section before trying to route around a column of its siblings.
function membershipPath(a: Obstacle, b: Obstacle, boxes: Obstacle[]) {
  if (!blocker(a, b, boxes)) return [];
  const approaches = [
    { x: b.x + Math.sign(a.x - b.x) * (b.halfWidth + 10), y: b.y + 18 * Math.sign(a.y - b.y) },
    { x: b.x + 28 * Math.sign(a.x - b.x), y: b.y + Math.sign(a.y - b.y) * (b.halfHeight + 10) },
  ];
  if (Math.abs(b.y - a.y) * b.halfWidth > Math.abs(b.x - a.x) * b.halfHeight) approaches.reverse();
  const port = approaches.find((p) => !blocker(a, p, boxes) && !blocker(p, b, boxes));
  return port ? [port] : detour(a, b, boxes);
}

// Estimate the visible endpoints of a quadratic after clipping at the card borders.
function boundary(box: Obstacle, control: Position) {
  const x = control.x - box.x,
    y = control.y - box.y;
  const t = Math.min((box.halfWidth - 9) / Math.abs(x), (box.halfHeight - 9) / Math.abs(y));
  return { x: box.x + x * t, y: box.y + y * t };
}

function arcClear(a: Obstacle, b: Obstacle, boxes: Obstacle[], offset: number) {
  const ratio = offset / distance(a, b);
  const c = { x: (a.x + b.x) / 2 - (b.y - a.y) * ratio, y: (a.y + b.y) / 2 + (b.x - a.x) * ratio };
  const start = boundary(a, c),
    end = boundary(b, c);
  let previous = start;
  for (let i = 1; i <= 12; i++) {
    const t = i / 12,
      u = 1 - t;
    const point = {
      x: u * u * start.x + 2 * t * u * c.x + t * t * end.x,
      y: u * u * start.y + 2 * t * u * c.y + t * t * end.y,
    };
    if (
      boxes.some(
        (box) =>
          box !== a && box !== b && intersects(previous, point, box, box.halfWidth, box.halfHeight),
      )
    )
      return false;
    previous = point;
  }
  return true;
}

function courseArc(a: Obstacle, b: Obstacle, boxes: Obstacle[], center: Position) {
  const normal = side(a, b, center) > 0 ? -1 : 1;
  const length = distance(a, b);
  if (!length) return;
  for (const height of [Math.min(30, length * 0.075), 72, 138, 210, 286]) {
    if (height > length * 0.46) break;
    for (const offset of [normal * height, -normal * height])
      if (arcClear(a, b, boxes, offset)) return offset;
  }
}

// Give consecutive paths around the same corner separate tracks if the corridor allows it.
function separate(
  bends: Position[],
  a: Obstacle,
  b: Obstacle,
  boxes: Obstacle[],
  used: Set<Position>,
) {
  const result = [...bends];
  bends.forEach((point, i) => {
    if (!used.has(point)) {
      used.add(point);
      return;
    }
    const start = result[i - 1] ?? a,
      end = bends[i + 1] ?? b;
    const dx = end.x - start.x,
      dy = end.y - start.y;
    const length = Math.hypot(dx, dy);
    if (!length) return;
    for (const shift of [12, -12, 6, -6]) {
      const candidate = { x: point.x - (shift * dy) / length, y: point.y + (shift * dx) / length };
      if (!blocker(start, candidate, boxes) && !blocker(candidate, end, boxes)) {
        result[i] = candidate;
        return;
      }
    }
  });
  return result;
}

type Diagram = { boxes: Obstacle[]; center: Position; used: Set<Position> };

function route(edge: EdgeSingular, a: Obstacle, b: Obstacle, { boxes, center, used }: Diagram) {
  const arc =
    edge.hasClass("similar") && !edge.hasClass("dense")
      ? courseArc(a, b, boxes, center)
      : undefined;
  if (arc !== undefined) {
    edge.data("curve", [arc]);
    edge.removeClass("routed").addClass("arc");
    return;
  }
  edge.removeClass("arc");
  const dx = b.x - a.x,
    dy = b.y - a.y;
  const length = Math.hypot(dx, dy);
  const path = (edge.hasClass("membership") ? membershipPath : detour)(a, b, boxes);
  const bends = edge.hasClass("dense") ? path : separate(path, a, b, boxes, used);
  if (!length || !bends.length) {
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
            obstacle(node.position(), { width: node.data("width"), height: node.data("height") }),
          ] as const,
      ),
  );
  const boxes = [...byId.values()];
  const center = { x: 0, y: 0 };
  for (const box of boxes) {
    center.x += box.x / boxes.length;
    center.y += box.y / boxes.length;
  }
  const diagram = { boxes, center, used: new Set<Position>() };
  graph.batch(() => {
    const edges = graph.edges();
    edges.toggleClass("dense", edges.length > 100);
    edges.forEach((edge) => {
      const a = byId.get(edge.source().id()),
        b = byId.get(edge.target().id());
      if (a && b) route(edge, a, b, diagram);
    });
  });
}
