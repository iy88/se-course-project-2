import { useQuery } from "@tanstack/react-query";
import { Link } from "@tanstack/react-router";
import { useState } from "react";
import { Pagination } from "../components/Pagination";
import { EmptyState, LoadingScreen } from "../components/StatusPanel";
import { courseReviewApi } from "../features/course-review/api";
import { reviewStatusLabels } from "../features/course-review/labels";
import { courseReviewErrorMessage } from "../features/course-review/messages";
import { protectedQueryKey } from "../identity";
import { pageSizes } from "../search";
import type { CoursePageProps } from "./CourseAdminPage";

const publications = { DRAFT: "尚未上线", PUBLISHED: "已上线", OFFLINE: "已下线" };
const reviews = { ...reviewStatusLabels, NOT_SUBMITTED: "未提交" };
const dates = new Intl.DateTimeFormat("zh-CN", { dateStyle: "medium", timeStyle: "short" });

export function AllCourses({ search, onChange }: CoursePageProps) {
  const { page = 1, size = 20, keyword } = search;
  const query = useQuery({
    queryKey: protectedQueryKey("course-authoring", "courses", "all", { page, size, keyword }),
    queryFn: () => courseReviewApi.allCourses({ page, size, keyword }),
    retry: false,
    gcTime: 0,
  });
  const data = query.data;
  return (
    <section className="panel all-courses">
      <div className="panel-heading">
        <h2>全部课程</h2>
        <CourseFilter
          key={keyword}
          keyword={keyword}
          onApply={(value) => onChange({ ...search, keyword: value, page: 1 })}
        />
      </div>
      {query.isPending ? (
        <LoadingScreen label="正在加载课程…" />
      ) : query.isError ? (
        <div className="notice notice-error" role="alert">
          {courseReviewErrorMessage(query.error, "课程加载失败。")}
          <button type="button" className="link-button" onClick={() => void query.refetch()}>
            重试
          </button>
        </div>
      ) : null}
      {data && (
        <>
          {data.items.length === 0 ? (
            <EmptyState>没有找到课程。</EmptyState>
          ) : (
            <div className="table-scroll" role="region" aria-label="全部课程列表" tabIndex={0}>
              <table className="table">
                <thead>
                  <tr>
                    {["课程名称", "维护教师", "发布状态", "最近审核", "更新时间", "操作"].map(
                      (label) => (
                        <th key={label} scope="col">
                          {label}
                        </th>
                      ),
                    )}
                  </tr>
                </thead>
                <tbody>
                  {data.items.map((row) => (
                    <tr key={row.courseId}>
                      <td>{row.name}</td>
                      <td>
                        {row.maintainers.map((item) => item.displayName).join("、") || "暂无"}
                      </td>
                      <td>{publications[row.publicationState]}</td>
                      <td>{reviews[row.reviewStatus]}</td>
                      <td>
                        <time dateTime={row.updatedAt}>
                          {dates.format(new Date(row.updatedAt))}
                        </time>
                      </td>
                      <td>
                        <Link
                          className="link-button"
                          to="/courses"
                          search={{ ...search, courseId: row.courseId }}
                        >
                          编辑课程
                        </Link>
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          )}
          <Pagination
            page={page}
            size={size}
            total={data.total}
            sizes={pageSizes}
            onPage={(next) => onChange({ ...search, page: next })}
            onSize={(next) => onChange({ ...search, size: next, page: 1 })}
          />
        </>
      )}
    </section>
  );
}

function CourseFilter({
  keyword,
  onApply,
}: {
  keyword?: string;
  onApply: (keyword?: string) => void;
}) {
  const [value, setValue] = useState(keyword ?? "");
  return (
    <form
      role="search"
      aria-label="搜索课程"
      className="taxonomy-search"
      onSubmit={(event) => {
        event.preventDefault();
        onApply(value.trim() || undefined);
      }}
    >
      <input
        type="search"
        aria-label="课程名称"
        placeholder="搜索课程名称"
        value={value}
        onChange={(event) => setValue(event.target.value)}
      />
      <button type="submit" className="button button-primary">
        查询
      </button>
    </form>
  );
}
