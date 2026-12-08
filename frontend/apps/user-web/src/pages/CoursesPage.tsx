import { Discovery } from "../components/Discovery";
import { courseCategories } from "../course-categories";

export function CoursesPage({ category }: { category?: string }) {
  const subject = courseCategories.find(({ id }) => id === category);
  return (
    <section className="page">
      <h1>{subject?.title ?? "课程目录"}</h1>
      <Discovery />
    </section>
  );
}
