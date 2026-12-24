import { courseDetailRoute } from "@project2/api-client";
import { Link } from "@tanstack/react-router";

export type CourseCardModel = {
  courseId: string;
  name: string;
  intro: string;
  category: { categoryId: string; name: string } | null;
  tagIds: readonly string[];
  cover: string | null;
  match?: { kind: string; excerpt: string };
  accessSummary?: { studentCount: number };
};

export function CourseCard({ course, reason }: { course: CourseCardModel; reason?: string }) {
  return (
    <li className="course-card">
      <Link
        to={courseDetailRoute}
        params={{ courseId: course.courseId }}
        className="course-card-link"
      >
        {course.cover ? (
          <img className="course-card-cover" src={course.cover} alt="" loading="lazy" />
        ) : (
          <span className="course-card-cover course-card-cover-empty" aria-hidden="true">
            {course.name.slice(0, 1)}
          </span>
        )}
        <span className="course-card-body">
          {course.category ? (
            <span className="course-card-category">{course.category.name}</span>
          ) : null}
          <strong className="course-card-title">{course.name}</strong>
          {course.match ? <span className="course-card-match">{course.match.excerpt}</span> : null}
          <span className="course-card-intro">{course.intro}</span>
          {course.accessSummary ? (
            <span className="course-card-count">{course.accessSummary.studentCount} 人访问</span>
          ) : null}
          {reason ? <span className="course-card-reason">{reason}</span> : null}
        </span>
      </Link>
    </li>
  );
}
