type BrowsedCourse = {
  id: string;
  title: string;
  coverUrl: string;
  visitedAt: string;
  visitedLabel: string;
};

export function RecentCourses({ courses = [] }: { courses?: readonly BrowsedCourse[] }) {
  const ordered = [...courses].sort(
    (left, right) => Date.parse(right.visitedAt) - Date.parse(left.visitedAt),
  );
  return (
    <section aria-labelledby="history-title">
      <h2 id="history-title">最近浏览</h2>
      {ordered.length === 0 ? (
        <p className="section-empty">暂无浏览记录。</p>
      ) : (
        <ol className="recent-courses">
          {ordered.map((course) => (
            <li key={course.id}>
              <img src={course.coverUrl} alt="" loading="lazy" />
              <div>
                <strong>{course.title}</strong>
                <time dateTime={course.visitedAt}>{course.visitedLabel}</time>
              </div>
            </li>
          ))}
        </ol>
      )}
    </section>
  );
}
