import { NavigationIcon } from "@project2/ui/shell";
import { Link } from "@tanstack/react-router";
import { useQueryClient } from "@tanstack/react-query";
import { TocColumn } from "../components/reading/CourseToc";
import { ReadingMarkdown } from "../components/reading/ReadingMarkdown";
import { SectionReadingPane } from "../components/reading/SectionReadingPane";
import {
  courseOutlineQueryKey,
  useCourseDetail,
  useCourseOutline,
} from "../hooks/use-course-reading";
import { useLearningVisit } from "../hooks/use-learning-visit";
import { useSectionPrefetch } from "../hooks/use-section-prefetch";
import { useSectionReading } from "../hooks/use-section-reading";
import { isResourceId } from "../reading/api";
import { chapterOf } from "../reading/prefetch-budget";
import { clearCourseCache } from "../reading/section-cache";
import type { MarkdownRenderer } from "../reading/types";
import { sessionIdentity, useSessionState } from "../session";

function InvalidSection() {
  return (
    <section className="status-card" role="alert">
      <h2>无法打开本节</h2>
      <p>本节地址无效，请从课程目录重新进入。</p>
      <Link
        to="/courses"
        search={{}}
        className="navigation-icon-link button"
        aria-label="返回课程目录"
        title="返回课程目录"
      >
        <NavigationIcon name="back" />
      </Link>
    </section>
  );
}

type Props = {
  courseId: string;
  sectionId: string;
  /** Injection point for the shared safe renderer; production uses ReadingMarkdown. */
  MarkdownDisplay?: MarkdownRenderer;
};

/**
 * Section reading. A cached body is shown first and then revalidated with C-04; only a direct
 * read or a 204 revalidation reports the visit and unlocks the reference entries.
 */
export function SectionPage({ courseId, sectionId, MarkdownDisplay = ReadingMarkdown }: Props) {
  const valid = isResourceId(courseId) && isResourceId(sectionId);
  const queryClient = useQueryClient();
  const outline = useCourseOutline(courseId, valid);
  const detail = useCourseDetail(courseId, valid);
  const identity = sessionIdentity(useSessionState());
  const visit = useLearningVisit();
  const contentId = outline.data?.contentId;
  const chapter = outline.data ? chapterOf(outline.data, sectionId) : undefined;

  const { state, retry } = useSectionReading({
    courseId,
    sectionId,
    contentId,
    contentResolved: valid && !outline.isPending,
    onReady: (body) => {
      void visit.report({ courseId, contentId: body.contentId, sectionId });
    },
    onStaleVersion: () => {
      clearCourseCache(courseId);
      void queryClient.invalidateQueries({ queryKey: courseOutlineQueryKey(courseId) });
      retry();
    },
  });

  useSectionPrefetch({
    courseId,
    accountKey: identity?.accountId ?? "anonymous",
    outline: outline.data,
    currentSectionId: sectionId,
    enabled: state.status === "ready",
  });

  if (!valid) return <InvalidSection />;

  return (
    <div className="reading-page">
      <TocColumn
        courseId={courseId}
        outline={outline.data}
        currentSectionId={sectionId}
        loading={outline.isPending}
        onRetry={() => void outline.refetch()}
      />
      <SectionReadingPane
        courseId={courseId}
        sectionId={sectionId}
        courseName={detail.data?.name}
        chapter={chapter}
        state={state}
        MarkdownDisplay={MarkdownDisplay}
        visitState={visit.state}
        onRefresh={() => {
          void queryClient.invalidateQueries({ queryKey: courseOutlineQueryKey(courseId) });
          retry();
        }}
        onRetry={retry}
        onRetryVisit={(visitContentId) => {
          void visit.retry({ courseId, contentId: visitContentId, sectionId });
        }}
      />
    </div>
  );
}
