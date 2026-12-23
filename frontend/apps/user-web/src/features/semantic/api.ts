import type { components } from "@project2/api-client";
import { api } from "../../api";

export type SemanticGraph = components["schemas"]["SemanticGraph"];
export type SemanticNode = components["schemas"]["SemanticNode"];
export type SemanticEdge = components["schemas"]["SemanticEdge"];
export type SemanticNodePage = components["schemas"]["SemanticNodePage"];
export type SemanticRecommendations = components["schemas"]["SemanticRecommendations"];

export type GraphScope = {
  courseId?: string;
  sectionId?: string;
  includeCrossCourse?: boolean;
  projectionId?: string | null;
  cursor?: string | null;
};

export function readGraph(
  { courseId, sectionId, includeCrossCourse, projectionId, cursor }: GraphScope,
  signal: AbortSignal,
) {
  return courseId
    ? api.request<SemanticGraph>(`/courses/${encodeURIComponent(courseId)}/semantic-network`, {
        signal,
        query: { focusSectionId: sectionId, includeCrossCourse, projectionId, cursor },
      })
    : api.request<SemanticGraph>("/semantic-network", {
        signal,
        query: { mode: "COURSE", projectionId, cursor },
      });
}

export function findNodes(q: string, cursor: string | null, signal: AbortSignal) {
  return api.request<SemanticNodePage>("/semantic-network/nodes", {
    signal,
    query: { q, cursor },
  });
}

export const RECOMMENDATION_LIMIT = 4;

export function readRecommendations(signal: AbortSignal) {
  return api.request<SemanticRecommendations>("/me/recommendations", {
    signal,
    query: { limit: RECOMMENDATION_LIMIT },
  });
}

const updateFormatter = new Intl.DateTimeFormat("zh-CN", {
  dateStyle: "medium",
  timeStyle: "short",
});

export function formatUpdateTime(value: string) {
  return updateFormatter.format(new Date(value));
}
