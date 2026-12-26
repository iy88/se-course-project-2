import type { Core, Position } from "cytoscape";
import { detour, obstacle, side } from "./routing";

type Link = [number, number];

function linksIn(graph: Core, keys: string[]): Link[] {
  const links: Link[] = [];
  keys.forEach((key, i) => {
    const neighbors = new Set(
      graph
        .getElementById(key)
        .neighborhood("node")
        .map((node) => node.id()),
    );
    for (let j = 0; j < i; j++) if (neighbors.has(keys[j])) links.push([i, j]);
  });
  return links;
}

function staggered(count: number, compact: boolean) {
  const columns = compact ? 2 : 3;
  const rows = Math.ceil(count / columns);
  const short = Math.floor((rows - 1) / 2);
  const positions: Position[] = [];
  for (let row = 0; row < rows; row++) {
    const n = row === short ? count - columns * (rows - 1) : columns;
    for (let i = 0; i < n; i++) {
      positions.push({
        x: (i - (n - 1) / 2) * (compact ? 244 : 334),
        y: row * (compact ? 164 : 181),
      });
    }
  }
  return positions;
}

function cross(a: Position, b: Position, c: Position, d: Position) {
  return side(a, b, c) * side(a, b, d) < -0.001 && side(c, d, a) * side(c, d, b) < -0.001;
}

function routeCosts(points: Position[]) {
  const boxes = points.map((point) => obstacle(point));
  const paths = boxes.flatMap((a) =>
    boxes.map((b) => {
      const path = [a, ...detour(a, b, boxes), b];
      const segments = path.slice(1).map((end, i) => ({ start: path[i], end }));
      const length = segments.reduce(
        (sum, { start, end }) => sum + Math.hypot((start.x - end.x) / 300, (start.y - end.y) / 160),
        0,
      );
      return { segments, cost: length + (segments.length - 1) * 1.5 };
    }),
  );
  return paths.map(({ segments, cost }) => ({
    cost,
    crossings: paths.map((other) =>
      segments.reduce(
        (total, { start, end }) =>
          total + other.segments.filter((s) => cross(start, end, s.start, s.end)).length,
        0,
      ),
    ),
  }));
}

function costOf(points: Position[], links: Link[]) {
  // Cache pairwise route intersections, including bends, before evaluating permutations.
  const costs = routeCosts(points);
  return (order: number[]) => {
    const paths = links.map(([i, j]) => order[i] * points.length + order[j]);
    let total = 0;
    paths.forEach((index, i) => {
      total += costs[index].cost;
      for (let j = 0; j < i; j++) total += costs[index].crossings[paths[j]] * 5;
    });
    return total;
  };
}

function improve(order: number[], cost: (order: number[]) => number) {
  let current = cost(order);
  for (let round = 0; round < 4; round++) {
    const previous = current;
    for (let i = 1; i < order.length; i++) {
      for (let j = 0; j < i; j++) {
        [order[i], order[j]] = [order[j], order[i]];
        const next = cost(order);
        if (next < current - 0.001) current = next;
        else [order[i], order[j]] = [order[j], order[i]];
      }
    }
    if (previous === current) break;
  }
  return current;
}

// Optimize only small components. Stable starts and strict improvement keep resets reproducible.
function optimize(slots: Position[], links: Link[]) {
  const cost = costOf(slots, links);
  let best = Infinity;
  let result = slots;
  for (let start = 0; start < slots.length; start++) {
    const order = slots.map((_, i) => (start + i) % slots.length);
    const current = improve(order, cost);
    if (current < best - 0.001) {
      best = current;
      result = order.map((i) => slots[i]);
    }
  }
  return result;
}

// Keep chapter membership spokes inside the ring and neighboring topics along its boundary.
function perimeter(count: number, aspect: number) {
  const half = Math.floor(count / 2);
  const across = Math.max(1, Math.min(half - 1, Math.round((half * aspect) / (aspect + 2))));
  const down = half - across;
  const width = (across + 0.85) * 118;
  const height = (down + 0.85 + (count % 2)) * 57;
  const positions = [{ x: 0, y: 0 }];
  for (const sign of [1, -1]) {
    for (let i = 0; i < across; i++) {
      const offset = i - (across - 1) / 2;
      positions.push({ x: sign * 236 * offset, y: -sign * height });
    }
    const rows = down + (sign === 1 ? count % 2 : 0);
    for (let i = 0; i < rows; i++) {
      positions.push({ x: sign * width, y: sign * 114 * (i - (rows - 1) / 2) });
    }
  }
  return positions;
}

export function arrange(graph: Core, keys: string[], compact: boolean, points: Position[]) {
  if (keys.length < 5 || keys.length > 26) return points;
  if (keys.some((key) => graph.getElementById(key).hasClass("section"))) {
    return keys.length > 8
      ? perimeter(keys.length - 1, graph.width() / Math.max(1, graph.height()))
      : points;
  }
  if (keys.length > 10) return points;
  const links = linksIn(graph, keys);
  if (links.length < keys.length) return points;
  return optimize(staggered(keys.length, compact), links);
}
