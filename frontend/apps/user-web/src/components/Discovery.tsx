type PublicCourseCard = {
  id: string;
  title: string;
  summary: string;
  coverUrl: string;
};

export type PublicCourseGroup = {
  id: string;
  title: string;
  courses: readonly PublicCourseCard[];
};

function CourseCard({ course }: { course: PublicCourseCard }) {
  return (
    <li className="discovery-card">
      <img src={course.coverUrl} alt="" loading="lazy" />
      <h4>{course.title}</h4>
      <p>{course.summary}</p>
    </li>
  );
}

export function Discovery({
  groups = [],
  emptyMessage = "暂无公开课程。",
}: {
  groups?: readonly PublicCourseGroup[];
  emptyMessage?: string;
}) {
  const publishedGroups = groups.filter(({ courses }) => courses.length > 0);
  return (
    <section id="discover" className="discovery-section" aria-labelledby="discover-title">
      <h2 id="discover-title">发现课程</h2>
      {publishedGroups.length === 0 ? (
        <p className="section-empty">{emptyMessage}</p>
      ) : (
        publishedGroups.map((group) => (
          <div className="discovery-group" key={group.id}>
            <h3>{group.title}</h3>
            <ul className="discovery-grid">
              {group.courses.map((course) => (
                <CourseCard course={course} key={course.id} />
              ))}
            </ul>
          </div>
        ))
      )}
    </section>
  );
}
