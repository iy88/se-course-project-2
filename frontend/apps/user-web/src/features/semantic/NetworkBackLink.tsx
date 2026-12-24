import { NavigationIcon } from "@project2/ui/shell";
import { Link } from "@tanstack/react-router";
import { ReadingLink } from "../../components/reading/ReadingLink";

export function NetworkBackLink({ courseId }: { courseId?: string }) {
  return courseId ? (
    <ReadingLink className="back-link" courseId={courseId} aria-label="返回课程" title="返回课程">
      <NavigationIcon name="back" />
    </ReadingLink>
  ) : (
    <Link
      className="back-link"
      to="/courses"
      search={{}}
      aria-label="返回课程目录"
      title="返回课程目录"
    >
      <NavigationIcon name="back" />
    </Link>
  );
}
