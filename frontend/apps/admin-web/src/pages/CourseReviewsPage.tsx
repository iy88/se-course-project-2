import { useQuery } from "@tanstack/react-query";
import { useState, type FormEvent } from "react";
import { Pagination } from "../components/Pagination";
import { EmptyState, LoadingScreen } from "../components/StatusPanel";
import {
  courseReviewApi,
  courseReviewStatuses,
  courseReviewTypes,
  type CourseReviewQueuePage,
  type CourseReviewRequestView,
  type CourseReviewStatus,
  type CourseReviewType,
} from "../features/course-review/api";
import { reviewStatusLabels, reviewTypeLabels } from "../features/course-review/labels";
import { courseReviewErrorMessage } from "../features/course-review/messages";
import { protectedQueryKey } from "../identity";
import { formatDateTime } from "../labels";

const pageSizes = [10, 20, 50] as const;

function selectFilter<T extends string>(
  value: FormDataEntryValue | null,
  allowed: readonly T[],
): T | undefined {
  return typeof value === "string" && (allowed as readonly string[]).includes(value)
    ? (value as T)
    : undefined;
}

export type CourseReviewSearch = {
  page: number;
  size: number;
  type?: CourseReviewType;
  status?: CourseReviewStatus;
};

function ReviewFilters({
  search,
  onApply,
}: {
  search: CourseReviewSearch;
  onApply: (event: FormEvent<HTMLFormElement>) => void;
}) {
  return (
    <form className="filters" key={JSON.stringify(search)} onSubmit={onApply}>
      <label className="field">
        <span>申请类型</span>
        <select name="type" defaultValue={search.type ?? ""}>
          <option value="">全部</option>
          {courseReviewTypes.map((type) => (
            <option key={type} value={type}>
              {reviewTypeLabels[type]}
            </option>
          ))}
        </select>
      </label>
      <label className="field">
        <span>审核状态</span>
        <select name="status" defaultValue={search.status ?? ""}>
          <option value="">全部</option>
          {courseReviewStatuses.map((status) => (
            <option key={status} value={status}>
              {reviewStatusLabels[status]}
            </option>
          ))}
        </select>
      </label>
      <div className="filters-actions">
        <button type="submit" className="button button-primary">
          查询
        </button>
      </div>
    </form>
  );
}

function CourseNameCell({ request }: { request: CourseReviewRequestView }) {
  const detail = useQuery({
    queryKey: protectedQueryKey("course-review-requests", "detail", request.requestId),
    queryFn: () => courseReviewApi.detail(request.requestId),
    retry: false,
  });
  if (detail.isPending) return <span className="muted">正在加载课程名称…</span>;
  if (detail.isError) return <span title={request.courseId}>课程信息不可用</span>;
  const name = detail.data.candidate?.content.name ?? detail.data.previous?.content.name;
  return <span>{name ?? "课程名称不可用"}</span>;
}

function ReviewTable({
  items,
  onOpenRequest,
}: {
  items: CourseReviewRequestView[];
  onOpenRequest?: (requestId: string) => void;
}) {
  return (
    <div className="table-scroll" role="region" aria-label="课程审核申请列表" tabIndex={0}>
      <table className="table">
        <thead>
          <tr>
            <th scope="col">课程</th>
            <th scope="col">类型</th>
            <th scope="col">状态</th>
            <th scope="col">申请人</th>
            <th scope="col">目标版本</th>
            <th scope="col">提交时间</th>
            <th scope="col">操作</th>
          </tr>
        </thead>
        <tbody>
          {items.map((request) => (
            <tr key={request.requestId}>
              <td>
                <CourseNameCell request={request} />
              </td>
              <td>{reviewTypeLabels[request.type]}</td>
              <td>{reviewStatusLabels[request.status]}</td>
              <td>{request.applicant.displayName}</td>
              <td>{request.targetRevision ?? "—"}</td>
              <td>{formatDateTime(request.submittedAt)}</td>
              <td>
                {onOpenRequest ? (
                  <button
                    type="button"
                    className="link-button"
                    onClick={() => onOpenRequest(request.requestId)}
                  >
                    详情
                  </button>
                ) : (
                  <a className="link-button" href={`/course-review-requests/${request.requestId}`}>
                    详情
                  </a>
                )}
              </td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}

function ReviewResults({
  data,
  onOpenRequest,
  onPage,
  onSize,
}: {
  data: CourseReviewQueuePage;
  onOpenRequest?: (requestId: string) => void;
  onPage: (page: number) => void;
  onSize: (size: number) => void;
}) {
  return (
    <>
      <ReviewTable items={data.items} onOpenRequest={onOpenRequest} />
      <Pagination
        page={data.page}
        size={data.size}
        total={data.total}
        sizes={pageSizes}
        onPage={onPage}
        onSize={onSize}
      />
    </>
  );
}

export function CourseReviewsPage({
  initialSearch,
  onOpenRequest,
}: {
  initialSearch?: Partial<CourseReviewSearch>;
  onOpenRequest?: (requestId: string) => void;
} = {}) {
  const [search, setSearch] = useState<CourseReviewSearch>({
    page: initialSearch?.page ?? 1,
    size: initialSearch?.size ?? 20,
    ...(initialSearch?.type ? { type: initialSearch.type } : {}),
    ...(initialSearch?.status ? { status: initialSearch.status } : {}),
  });
  const reviews = useQuery({
    queryKey: protectedQueryKey("course-review-requests", "list", search),
    queryFn: () =>
      courseReviewApi.list({
        page: search.page,
        size: search.size,
        ...(search.type ? { type: search.type } : {}),
        ...(search.status ? { status: search.status } : {}),
      }),
    retry: false,
    placeholderData: (previous) => previous,
  });

  function applyFilters(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const data = new FormData(event.currentTarget);
    setSearch((current) => ({
      page: 1,
      size: current.size,
      type: selectFilter(data.get("type"), courseReviewTypes),
      status: selectFilter(data.get("status"), courseReviewStatuses),
    }));
  }

  return (
    <section className="panel">
      <div className="panel-heading">
        <h2>课程审核</h2>
      </div>
      <p className="panel-hint">审核队列包含首次上线、更新上线和下线申请；通过不等于已经发布。</p>
      <ReviewFilters search={search} onApply={applyFilters} />

      {reviews.isPending ? <LoadingScreen label="正在加载课程审核申请…" /> : null}
      {reviews.isError ? (
        <div className="notice notice-error" role="alert">
          {courseReviewErrorMessage(reviews.error, "课程审核列表加载失败，请重试。")}
          <button type="button" className="link-button" onClick={() => void reviews.refetch()}>
            重试
          </button>
        </div>
      ) : null}
      {reviews.data && reviews.data.items.length === 0 ? (
        <EmptyState>没有符合条件的审核申请。</EmptyState>
      ) : null}
      {reviews.data && reviews.data.items.length > 0 ? (
        <ReviewResults
          data={reviews.data}
          onOpenRequest={onOpenRequest}
          onPage={(page) => setSearch((current) => ({ ...current, page }))}
          onSize={(size) => setSearch((current) => ({ ...current, page: 1, size }))}
        />
      ) : null}
    </section>
  );
}
