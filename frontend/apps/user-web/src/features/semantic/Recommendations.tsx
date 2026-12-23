import { useQuery } from "@tanstack/react-query";
import { CourseCard } from "../../components/CourseCard";
import { protectedQueryKey, type Identity } from "../../identity";
import { RECOMMENDATION_LIMIT, readRecommendations, formatUpdateTime } from "./api";
import "./recommendations.css";

export function Recommendations({ identity }: { identity: Identity }) {
  const query = useQuery({
    queryKey: protectedQueryKey(identity, "recommendations", RECOMMENDATION_LIMIT),
    queryFn: ({ signal }) => readRecommendations(signal),
    retry: false,
    staleTime: 60_000,
  });

  if (!query.isPending && !query.isError && !query.data.items.length) return null;

  const data = query.isError ? undefined : query.data;
  return (
    <section className="recommendation-section" aria-labelledby="recommendation-heading">
      <header className="recommendation-header">
        <div>
          <h3 id="recommendation-heading">为你推荐</h3>
          <p className="muted">根据近期学习内容发现相关课程</p>
        </div>
        {data?.computedAt ? (
          <p className="recommendation-updated" role="status">
            {data.recommendationAvailability === "UPDATING" ? "后台更新中 · " : "更新于 "}
            <time dateTime={data.computedAt}>{formatUpdateTime(data.computedAt)}</time>
          </p>
        ) : null}
      </header>
      {query.isPending ? (
        <div
          className="course-grid recommendation-skeletons"
          role="status"
          aria-label="正在读取推荐课程"
        >
          {Array.from({ length: RECOMMENDATION_LIMIT }, (_, index) => (
            <span className="recommendation-skeleton" key={index} />
          ))}
        </div>
      ) : query.isError ? (
        <div className="learning-records-error" role="alert">
          <p>暂时无法读取推荐课程。</p>
          <button
            type="button"
            className="button button-secondary"
            disabled={query.isFetching}
            onClick={() => void query.refetch()}
          >
            重试推荐
          </button>
        </div>
      ) : (
        <ul className="course-grid recommendation-grid">
          {query.data.items.slice(0, RECOMMENDATION_LIMIT).map((course) => (
            <CourseCard
              key={course.courseId}
              course={course}
              reason={course.reason ? `与「${course.reason.title}」相关` : undefined}
            />
          ))}
        </ul>
      )}
    </section>
  );
}
