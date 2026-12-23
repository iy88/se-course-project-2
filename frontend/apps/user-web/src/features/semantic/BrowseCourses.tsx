import { Link } from "@tanstack/react-router";
import { ReadingLink } from "../../components/reading/ReadingLink";

export function BrowseCourses({ courseId }: { courseId?: string }) {
  return courseId ? (
    <ReadingLink className="button button-secondary" courseId={courseId}>
      返回课程
    </ReadingLink>
  ) : (
    <Link className="button button-secondary" to="/courses" search={{}}>
      浏览课程
    </Link>
  );
}
