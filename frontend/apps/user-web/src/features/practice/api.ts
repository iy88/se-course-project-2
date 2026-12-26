import { ApiError, type components } from "@project2/api-client";
import { useQueryClient, useMutation, useQuery } from "@tanstack/react-query";
import { api } from "../../api";
import { protectedQueryKey, type Identity } from "../../identity";
import { recentLearningQueryKeys } from "../../learning/records";

type Schema = components["schemas"];
export type Paper = Schema["PracticePaper"];
export type Target = Schema["PracticeTarget"];
export type Result = Schema["PracticeResult"];
export type Summary = Schema["PracticeSummary"];
export type Mistake = Schema["MistakeEntry"];
export type Question = Schema["PracticeQuestion"];

export function practiceError(error: unknown) {
  if (error instanceof ApiError) {
    if (error.status === 409) return "练习已更新，请重新打开后作答。";
    if (error.status === 404 || error.status === 403) return "练习不存在或暂不可用。";
    if (error.status === 422 || error.status === 400) return "请检查每道题的选项。";
  }
  return "操作未完成，请稍后重试。";
}
function paperKey(identity: Identity, courseId: string, sectionId?: string) {
  return protectedQueryKey(identity, "paper", courseId, sectionId);
}
export function usePaper(identity: Identity, courseId: string, sectionId?: string) {
  return useQuery({
    queryKey: paperKey(identity, courseId, sectionId),
    queryFn: ({ signal }) =>
      api.request<Paper>(`/courses/${courseId}/practice`, { signal, query: { sectionId } }),
    refetchOnWindowFocus: false,
    retry: false,
  });
}
export function useAttempt(identity: Identity, attemptId?: string) {
  return useQuery({
    queryKey: protectedQueryKey(identity, "attempt", attemptId),
    enabled: Boolean(attemptId),
    queryFn: ({ signal }) => api.request<Result>(`/me/practice-attempts/${attemptId}`, { signal }),
    staleTime: Infinity,
    retry: false,
  });
}
export function useGrade(identity: Identity, target: Target) {
  const client = useQueryClient();
  return useMutation({
    mutationFn: (selections: number[]) =>
      api.request<Result>(`/courses/${target.courseId}/practice/attempts`, {
        method: "POST",
        body: { versionId: target.versionId, selections },
      }),
    onSuccess: (result) => {
      client.setQueryData(protectedQueryKey(identity, "attempt", result.summary.attemptId), result);
      const keys = [protectedQueryKey(identity, "library", "history"), ...recentLearningQueryKeys];
      for (const queryKey of keys) void client.invalidateQueries({ queryKey });
    },
  });
}
export function useFavorite(
  identity: Identity,
  courseId: string,
  section?: { sectionId: string | null },
) {
  const client = useQueryClient();
  const path = `/courses/${courseId}/${section ? "practice/" : ""}favorite`;
  const key = protectedQueryKey(identity, "favorite", courseId);
  const course = useQuery({
    queryKey: key,
    enabled: !section,
    queryFn: ({ signal }) => api.request<{ saved: boolean }>(path, { signal }),
    retry: false,
  });
  const update = useMutation({
    mutationFn: (saved: boolean) =>
      api.request<{ saved: boolean }>(path, { method: "PUT", body: { ...section, saved } }),
    onSuccess: async (saved) => {
      const queryKey = section ? paperKey(identity, courseId, section.sectionId ?? undefined) : key;
      await client.cancelQueries({ queryKey });
      if (section)
        client.setQueryData<Paper>(queryKey, (paper) =>
          paper ? { ...paper, favorite: saved.saved } : paper,
        );
      else client.setQueryData(key, saved);
      void client.invalidateQueries({
        queryKey: protectedQueryKey(identity, "library", "favorites"),
      });
    },
  });
  return { course, update };
}

export function usePaperMistakes(identity: Identity, versionId: string, enabled: boolean) {
  return useQuery({
    enabled,
    queryKey: protectedQueryKey(identity, "library", "mistakes", versionId),
    queryFn: async ({ signal }) => {
      const items: Mistake[] = [];
      for (let page = 1; page <= 40; page++) {
        const result = await api.request<Schema["MistakePage"]>("/me/mistakes", {
          signal,
          query: { versionId, size: 20, page },
        });
        items.push(...result.items);
        if (!result.items.length || items.length >= result.total) break;
      }
      return items;
    },
    retry: false,
  });
}

type NotebookChange = { attemptId: string; index: number } | { mistakeId: string };
export function useNotebookChange(identity: Identity) {
  const client = useQueryClient();
  return useMutation({
    mutationFn: (change: NotebookChange) =>
      "mistakeId" in change
        ? api.request<unknown>(`/me/mistakes/${change.mistakeId}`, { method: "DELETE" })
        : api.request<Mistake>(
            `/me/practice-attempts/${change.attemptId}/mistakes/${change.index}`,
            { method: "PUT" },
          ),
    onSuccess: () =>
      client.invalidateQueries({ queryKey: protectedQueryKey(identity, "library", "mistakes") }),
  });
}
