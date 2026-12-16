import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useEffect, useState } from "react";
import { courseAuthoringApi } from "./api";

/** Loads one course draft and keeps the displayed revision aligned with saves and refreshes. */
export function useCourseDraft(courseId: string) {
  const queryClient = useQueryClient();
  const draftQuery = useQuery({
    queryKey: ["protected", "course-authoring", "draft", courseId],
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
    void queryClient.invalidateQueries({ queryKey: ["protected", "course-authoring"] });
  }

  return { draftQuery, revision, refreshDraft, saved };
}
