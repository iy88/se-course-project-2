import { useQuery } from "@tanstack/react-query";
import { useMemo } from "react";
import { api } from "../../api";
import type { SemanticNode } from "./api";

const palette = [
  ["#ebf3ff", "#3378ec"],
  ["#fef3e7", "#ca741a"],
  ["#f4efff", "#8554dc"],
  ["#e8f8f4", "#0a917c"],
  ["#ffeadf", "#cb8255"],
  ["#eae5ff", "#9984d4"],
  ["#e8f5d7", "#86ad50"],
  ["#d9f3fb", "#55a2bf"],
  ["#fbebeb", "#cc7871"],
  ["#f4e4fb", "#b483c8"],
  ["#fcf3c8", "#b79e41"],
  ["#d9f3db", "#67a978"],
];
const neutral = ["#f1f4f8", "#8ba0b5"];
export type NetworkNode = SemanticNode & { fill: string; stroke: string };

// Use the same catalogue order across routes, independent of selection and graph filters.
export function useCategoryColors(nodes: SemanticNode[]): NetworkNode[] {
  const { data } = useQuery({
    queryKey: ["course-categories"],
    queryFn: () => api.courses.categories(),
    staleTime: 60_000,
  });
  return useMemo(() => {
    const ids = new Set(data?.items.map((item) => item.categoryId).sort());
    for (const id of nodes.flatMap((n) => (n.category ? [n.category.categoryId] : [])).sort())
      ids.add(id);
    const colors = new Map([...ids].map((id, i) => [id, palette[i % palette.length]]));
    return nodes.map((node) => {
      const [fill, stroke] = (node.category && colors.get(node.category.categoryId)) || neutral;
      return { ...node, fill, stroke };
    });
  }, [data, nodes]);
}
