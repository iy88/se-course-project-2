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
  if (!compact && count === 8) {
    // Two inner hubs and a staggered outer ring leave six distinct directions for branches.
    return [
      [0, 74],
      [317, 0],
      [679, 12],
      [280, 197],
      [571, 174],
      [190, 402],
      [556, 435],
      [924, 294],
    ].map(([x, y]) => ({ x, y }));
  }
  const columns = compact ? 2 : 3;
  const rows = Math.ceil(count / columns);
  const short = Math.floor((rows - 1) / 2);
  const positions: Position[] = [];
  for (let row = 0; row < rows; row++) {
    const n = row === short ? count - columns * (rows - 1) : columns;
    for (let i = 0; i < n; i++) {
      positions.push({
        x: (i - (n - 1) / 2) * (compact ? 278 : 368),
        y: row * (compact ? 178 : 198),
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
      const bends = detour(a, b, boxes);
      if (!bends) return { segments: [], cost: 10000 };
      const path = [a, ...bends, b];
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
          total +
          other.segments.reduce((sum, s) => {
            if ((start === s.start && end === s.end) || (start === s.end && end === s.start))
              return sum + 8;
            return sum + Number(cross(start, end, s.start, s.end));
          }, 0),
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

function improve(order: number[], cost: (order: number[]) => number, fixed: number) {
  let current = cost(order);
  for (let round = 0; round < 4; round++) {
    const previous = current;
    for (let i = 1; i < order.length; i++) {
      for (let j = fixed; j < i; j++) {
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
function optimize(slots: Position[], links: Link[], fixed = 0) {
  const cost = costOf(slots, links);
  let best = Infinity;
  let result = slots;
  for (let start = 0; start < slots.length - fixed; start++) {
    const order = slots.map((_, i) =>
      i < fixed ? i : fixed + ((start + i - fixed) % (slots.length - fixed)),
    );
    const current = improve(order, cost, fixed);
    if (current < best - 0.001) {
      best = current;
      result = order.map((i) => slots[i]);
    }
  }
  return result;
}

// Distribute a chain along a shallow curve. The projected spacing stays constant even at the ends.
function arc(
  count: number,
  step: number,
  depth: number,
  point: (along: number, rise: number) => Position,
) {
  return Array.from({ length: count }, (_, i) => {
    const offset = i - (count - 1) / 2;
    const fraction = (2 * offset) / Math.max(1, count - 1);
    return point(offset * step, (1 - fraction * fraction) * depth);
  });
}

// On portrait canvases put the title columns on either side of a clear center row.
function columns(count: number, courses: boolean) {
  const step = courses ? 94 : 77;
  const half = Math.ceil(count / 2);
  const slots = [{ x: 0, y: 0 }];
  for (const sign of [-1, 1]) {
    const rows = sign === -1 ? half : count - half;
    const upper = Math.floor(rows / 2);
    for (let i = 0; i < rows; i++) {
      const row = i - upper + (i >= upper ? 1 : 0);
      const x = (courses ? 154 : 129) + (40 * Math.abs(row)) / half;
      slots.push({ x: sign * x, y: -sign * (row * step + Math.sign(row) * 9) });
    }
  }
  return slots;
}

function perimeter(count: number, aspect: number, courses: boolean) {
  if (aspect < 0.83) return columns(count, courses);
  const half = Math.floor(count / 2);
  const across = Math.max(1, Math.min(half - 1, Math.round((half * aspect) / (aspect + 2.2))));
  const down = half - across;
  const stepX = courses ? 276 : 211,
    stepY = courses ? 112 : 94;
  const width = ((across + 1) * stepX) / 2;
  const height = ((down + 1 + (count % 2)) * stepY) / 2;
  const positions = [{ x: 0, y: 0 }];
  for (const sign of [1, -1]) {
    positions.push(
      ...arc(across, stepX, Math.min(85, height * 0.2), (x, r) => ({
        x: x * sign,
        y: -sign * (height + r),
      })),
    );
    const rows = down + (sign === 1 ? count % 2 : 0);
    positions.push(
      ...arc(rows, stepY, Math.min(145, width * 0.2), (y, r) => ({
        x: sign * (width + r),
        y: y * sign,
      })),
    );
  }
  return positions;
}

// Reserve the open side for the other courses. Only short topic links follow the perimeter.
function chapterSides(count: number, compact: boolean, courseHeight: number) {
  const span = compact ? Math.floor(count / 2) : Math.round(count * 0.31);
  const end = count - 2 * span;
  const width = compact ? 152 : (span - 1) * 212;
  const height = compact ? span * 79 + 56 : Math.max((end + 1) * 47, courseHeight / 2 + 100);
  const start = arc(span, compact ? 79 : 212, compact ? 38 : 94, (d, r) =>
    compact
      ? { x: -width - r, y: d + (span - 1) * 39.5 + 98 }
      : { x: d + (span - 5) * 106, y: -height - r },
  );
  const tail = arc(end, compact ? 212 : 94, compact ? 52 : 162, (d, r) =>
    compact ? { x: d, y: height + r } : { x: width + r, y: d },
  );
  const opposite = start.map(({ x, y }) => (compact ? { x: -x, y } : { x, y: -y })).reverse();
  return [...start, ...tail, ...opposite];
}

export function expandedLayout(graph: Core, hub: string, topics: string[], compact: boolean) {
  const courses = [
    hub,
    ...graph
      .nodes(".course")
      .map((n) => n.id())
      .filter((id) => id !== hub)
      .sort(),
  ];
  const grid = staggered(courses.length - 1, true);
  const bottom = Math.max(...grid.map((p) => p.y));
  const slots = grid.map(({ x, y }) =>
    compact ? { x, y: (y - bottom) * 0.68 - 154 } : { x: x - 465, y: y - bottom / 2 },
  );
  const cluster = optimize([{ x: 0, y: 0 }, ...slots], linksIn(graph, courses), 1);
  const sides = chapterSides(topics.length, compact, bottom);
  courses.forEach((id, i) => graph.getElementById(id).position(cluster[i]));
  topics.forEach((id, i) => graph.getElementById(id).position(sides[i]));
}

export function occupiedBy(positions: Position[], point: Position) {
  return positions.some((p) => Math.abs(p.x - point.x) < 266 && Math.abs(p.y - point.y) < 92);
}

export function arrange(graph: Core, keys: string[], compact: boolean, points: Position[]) {
  if (keys.length < 5 || keys.length > 26) return points;
  const chapters = keys.some((key) => graph.getElementById(key).hasClass("section"));
  const star =
    graph.getElementById(keys[0]).degree() === keys.length - 1 &&
    graph.edges().length === keys.length - 1;
  if (chapters || star) {
    const courses = keys.filter((key) => graph.getElementById(key).hasClass("course")).length;
    return keys.length > 8
      ? perimeter(keys.length - 1, graph.width() / Math.max(1, graph.height()), courses > 1)
      : points;
  }
  if (keys.length > 10) return points;
  const links = linksIn(graph, keys);
  if (links.length < keys.length) return points;
  return optimize(staggered(keys.length, compact), links);
}
