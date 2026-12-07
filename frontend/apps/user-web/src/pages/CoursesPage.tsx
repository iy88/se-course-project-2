import { Discovery } from "../components/Discovery";
import { courseCategories } from "../course-categories";

export function CoursesPage({ category, q }: { category?: string; q?: string }) {
  const subject = courseCategories.find(({ id }) => id === category);
  return (
    <section className="page">
      <h1>{q ? "课程搜索" : (subject?.title ?? "课程目录")}</h1>
      {q ? <p>搜索「{q}」</p> : null}
      <Discovery emptyMessage={q ? "没有找到匹配的课程。" : undefined} />
    </section>
  );
}
