import type { ReactNode } from "react";
import { ApiError } from "@project2/api-client";
import { Link } from "@tanstack/react-router";
import { useQuery } from "@tanstack/react-query";
import type { Identity } from "../identity";
import { courseOutlineQuery } from "../hooks/use-course-reading";
import { useRecentBrowsing, useRecentCourses } from "../hooks/use-recent-learning";
import { browseItemKey, mergeBrowsePages } from "../learning/browsing";
import { courseSectionProgress, type RecentCourse } from "../learning/records";
import type { CourseOutline } from "../reading/api";
import { BrowsePreviewItem, CourseCover, VisitTime, RecentPractice } from "./RecentBrowsingItems";
import { ReadingLink } from "./reading/ReadingLink";
import "../learning/records.css";

const PREVIEW_LIMIT = 3;
const RECENT_COURSE_LIMIT = 4;

function errorMessage(error: unknown) {
  return error instanceof ApiError && error.status === 403
    ? "当前账号无权查看学习记录。"
    : "学习记录暂不可用，请重试。";
}

function QueryError({
  error,
  label,
  onRetry,
}: {
  error: unknown;
  label: string;
  onRetry: () => void;
}) {
  return (
    <div className="learning-records-error" role="alert">
      <p>{errorMessage(error)}</p>
      <button type="button" className="button secondary" onClick={onRetry}>
        {label}
      </button>
    </div>
  );
}

function CourseSectionProgress({
  course,
  outline,
}: {
  course: RecentCourse;
  outline: CourseOutline;
}) {
  const { visited, total } = courseSectionProgress(course, outline);
  if (total === 0) return null;
  return (
    <div className="learning-course-progress">
      <p className="muted">
        已浏览 {visited} / {total} 节
      </p>
      <div
        className="learning-progress-track"
        role="progressbar"
        aria-label="章节进度"
        aria-valuemin={0}
        aria-valuemax={total}
        aria-valuenow={visited}
      >
        <span
          className="learning-progress-fill"
          style={{ inlineSize: `${Math.round((visited / total) * 100)}%` }}
        />
      </div>
    </div>
  );
}

function ResumeCourse({ course }: { course: RecentCourse }) {
  const resume = course.resumeSection;
  const outline = useQuery(courseOutlineQuery(course.courseId));
  return (
    <li className="learning-course">
      <ReadingLink
        courseId={course.courseId}
        sectionId={resume?.sectionId}
        className="learning-course-link"
      >
        <CourseCover cover={course.cover} title={course.title} />
        <div className="learning-course-body">
          <div>
            <h4>{course.title}</h4>
            <p className="muted">{resume?.title ?? "课程目录"}</p>
          </div>
          {outline.data ? <CourseSectionProgress course={course} outline={outline.data} /> : null}
          <div className="learning-course-meta">
            <VisitTime value={resume?.visitedAt ?? course.visitedAt} />
          </div>
        </div>
      </ReadingLink>
      <RecentPractice item={course} />
    </li>
  );
}

function RecentPreview({ browsing }: { browsing: ReturnType<typeof useRecentBrowsing> }) {
  const previewItems = browsing.data
    ? mergeBrowsePages(browsing.data.pages)
        .flatMap((day) => day.items.map((item) => ({ date: day.date, item })))
        .slice(0, PREVIEW_LIMIT)
    : [];
  return (
    <section aria-labelledby="recent-heading">
      <h3 id="recent-heading">最近浏览</h3>
      {browsing.isPending ? (
        <p className="muted" role="status">
          正在读取最近浏览…
        </p>
      ) : browsing.isError ? (
        <QueryError
          error={browsing.error}
          label="重试最近浏览"
          onRetry={() => void browsing.refetch()}
        />
      ) : previewItems.length === 0 ? (
        <p className="muted">暂无学习记录。</p>
      ) : (
        <ul className="learning-recent">
          {previewItems.map(({ date, item }) => (
            <BrowsePreviewItem key={`${date}:${browseItemKey(item)}`} item={item} />
          ))}
        </ul>
      )}
      {browsing.isSuccess ? (
        <Link to="/recent-browsing" className="button secondary small learning-view-all">
          显示全部记录
        </Link>
      ) : null}
    </section>
  );
}

function RecentCourses({ courses }: { courses: ReturnType<typeof useRecentCourses> }) {
  if (courses.isPending) {
    return (
      <p className="muted" role="status">
        正在读取继续学习…
      </p>
    );
  }
  if (courses.isError) {
    return (
      <QueryError
        error={courses.error}
        label="重试学习记录"
        onRetry={() => void courses.refetch()}
      />
    );
  }
  if (courses.data.items.length === 0) {
    return null;
  }
  return (
    <section aria-labelledby="resume-heading">
      <h3 id="resume-heading" className="learning-resume-heading">
        继续学习
      </h3>
      <ul className="learning-courses">
        {courses.data.items.slice(0, RECENT_COURSE_LIMIT).map((course) => (
          <ResumeCourse key={course.courseId} course={course} />
        ))}
      </ul>
    </section>
  );
}

function LearningBody({
  identity,
  recommendation,
}: {
  identity: Identity;
  recommendation?: ReactNode;
}) {
  const courses = useRecentCourses(identity);
  const browsing = useRecentBrowsing(identity, PREVIEW_LIMIT);
  return (
    <>
      <RecentCourses courses={courses} />
      {recommendation}
      <RecentPreview browsing={browsing} />
    </>
  );
}

export function PersonalLearning({
  identity,
  recommendation,
}: {
  identity: Identity;
  recommendation?: ReactNode;
}) {
  return (
    <section className="panel personal-learning" aria-label="我的学习">
      <LearningBody identity={identity} recommendation={recommendation} />
    </section>
  );
}
