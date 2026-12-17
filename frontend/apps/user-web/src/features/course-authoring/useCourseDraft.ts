import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useEffect, useState } from "react";
import { courseAuthoringApi } from "./api";

function draftQueryKey(courseId: string) {
  return ["protected", "course-authoring", "draft", courseId] as const;
}

/** Loads one course draft and keeps the displayed revision aligned with saves and refreshes. */
export function useCourseDraft(courseId: string) {
  const queryClient = useQueryClient();
  const draftQuery = useQuery({
    queryKey: draftQueryKey(courseId),
    queryFn: () => courseAuthoringApi.getDraft(courseId),
    retry: false,
  });
  const [revisionState, setRevisionState] = useState<{
    courseId: string;
    revision: number;
  } | null>(null);

  useEffect(() => {
    if (draftQuery.data) {
      setRevisionState({ courseId, revision: draftQuery.data.draftRevision });
    }
  }, [courseId, draftQuery.data]);

  const revision = revisionState?.courseId === courseId ? revisionState.revision : null;

  async function refreshDraft() {
    const result = await draftQuery.refetch();
    if (result.data) {
      setRevisionState({ courseId, revision: result.data.draftRevision });
    }
  }

  function saved(nextRevision: number) {
    setRevisionState({ courseId, revision: nextRevision });
    // Callers that need the refreshed draft await refreshDraft; other callers leave it stale so the
    // next mount fetches it once instead of refetching unrelated course-authoring queries now.
    void queryClient.invalidateQueries({ queryKey: draftQueryKey(courseId), refetchType: "none" });
  }

  return { draftQuery, revision, refreshDraft, saved };
}
