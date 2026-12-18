import { useQueries, useQuery, type UseQueryResult } from "@tanstack/react-query";
import { Link } from "@tanstack/react-router";
import { api } from "../api";
import { CourseCard } from "./CourseCard";

// The backend has no discovery-specific cap; each category asks for three cards.
export const DISCOVERY_LIMIT = 3;

function DiscoveryGroup({
  category,
  query,
}: {
  category: { categoryId: string; name: string };
  query: UseQueryResult<Awaited<ReturnType<typeof api.courses.discovery>>>;
}) {
  if (query.isPending) {
    return (
      <div className="discovery-group" aria-busy="true">
        <h3>{category.name}</h3>
        <p className="muted">正在加载课程…</p>
      </div>
    );
  }
  if (query.isError) {
    return (
      <div className="discovery-group" role="alert">
        <h3>{category.name}</h3>
        <p className="muted">暂时无法加载这个分类的课程。</p>
        <button
          type="button"
          className="button button-secondary button-sm"
          onClick={() => query.refetch()}
        >
          重试
        </button>
      </div>
    );
  }
  if (query.data.items.length === 0) {
    return null;
  }
  return (
    <div className="discovery-group">
      <div className="discovery-heading">
        <h3>{category.name}</h3>
        <Link to="/courses" search={{ category: category.categoryId }} className="link-button">
          查看全部
        </Link>
      </div>
      <ul className="course-grid">
        {query.data.items.map((course) => (
          <CourseCard course={course} key={course.courseId} />
        ))}
      </ul>
    </div>
  );
}

export function Discovery() {
  const categories = useQuery({
    queryKey: ["course-categories"],
    queryFn: () => api.courses.categories(),
    staleTime: 60_000,
  });

  const items = categories.data?.items ?? [];
  const groups = useQueries({
    queries: items.map(({ categoryId }) => ({
      queryKey: ["course-discovery", categoryId, DISCOVERY_LIMIT],
      queryFn: () => api.courses.discovery(categoryId, DISCOVERY_LIMIT),
    })),
  });
  const isEmpty = groups.every((group) => group.isSuccess && group.data.items.length === 0);

  return (
    <section id="discover" className="discovery-section" aria-labelledby="discover-title">
      <div className="discovery-section-head">
        <h2 id="discover-title">发现课程</h2>
        <Link to="/courses" search={{}} className="link-button">
          浏览全部课程
        </Link>
      </div>
      {categories.isPending ? (
        <p className="discovery-status" aria-busy="true">
          正在加载课程分类…
        </p>
      ) : categories.isError ? (
        <div className="section-empty" role="alert">
          <p>暂时无法加载课程发现。</p>
          <button
            type="button"
            className="button button-secondary button-sm"
            onClick={() => categories.refetch()}
          >
            重试
          </button>
        </div>
      ) : isEmpty ? (
        <p className="section-empty">暂无公开课程。</p>
      ) : (
        items.map((category, index) => (
          <DiscoveryGroup category={category} key={category.categoryId} query={groups[index]} />
        ))
      )}
    </section>
  );
}
