import { useCallback, useRef, useState } from "react";
import { useQueryClient } from "@tanstack/react-query";
import { recentBrowsingQueryKey, recentCoursesQueryKey } from "../learning/records";
import { recordLearningVisit } from "../reading/api";

export type VisitReport = { courseId: string; contentId: string; sectionId?: string };

export type VisitState =
  | { status: "idle" }
  | { status: "reporting" }
  | { status: "reported"; target: VisitReport }
  | { status: "failed"; error: unknown };

type OpenVisit = { key: string; visitId: string; reported: boolean };

function visitKey(target: VisitReport): string {
  return `${target.courseId}:${target.contentId}:${target.sectionId ?? ""}`;
}

/**
 * The independent access confirmation. One random `visitId` is created per open and reused by a
 * retry of that open; a later open of the same route gets a new id. Callers report only after the
 * body was rendered by a direct read or a successful C-04 revalidation.
 */
export function useLearningVisit() {
  const queryClient = useQueryClient();
  const open = useRef<OpenVisit | null>(null);
  const [state, setState] = useState<VisitState>({ status: "idle" });

  const send = useCallback(
    async (target: VisitReport, visit: OpenVisit) => {
      setState({ status: "reporting" });
      try {
        await recordLearningVisit({
          visitId: visit.visitId,
          courseId: target.courseId,
          contentId: target.contentId,
          ...(target.sectionId === undefined ? {} : { sectionId: target.sectionId }),
        });
        if (open.current === visit) setState({ status: "reported", target });
        void queryClient.invalidateQueries({ queryKey: recentCoursesQueryKey });
        void queryClient.invalidateQueries({ queryKey: recentBrowsingQueryKey });
      } catch (error) {
        visit.reported = false;
        if (open.current === visit) setState({ status: "failed", error });
      }
    },
    [queryClient],
  );

  const report = useCallback(
    async (target: VisitReport) => {
      const key = visitKey(target);
      const visit =
        open.current?.key === key
          ? open.current
          : { key, visitId: crypto.randomUUID(), reported: false };
      open.current = visit;
      // A repeated call inside one open (React StrictMode replays effects) must not add a report.
      if (visit.reported) return;
      visit.reported = true;
      await send(target, visit);
    },
    [send],
  );

  const retry = useCallback(
    async (target: VisitReport) => {
      const visit = open.current;
      if (!visit) return;
      visit.reported = true;
      await send(target, visit);
    },
    [send],
  );

  return { state, report, retry };
}
