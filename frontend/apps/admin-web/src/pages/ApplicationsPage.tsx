import { Link, useNavigate } from "@tanstack/react-router";
import type { FormEvent } from "react";
import { ListControls } from "../components/ListControls";
import { Pagination } from "../components/Pagination";
import { EmptyState, LoadingScreen } from "../components/StatusPanel";
import { useApplications, type ApplicationPage } from "../hooks/use-applications";
import {
  applicationSourceLabels,
  applicationStatusLabels,
  formatDateTime,
  sortLabel,
} from "../labels";
import { apiErrorMessage } from "../messages";
import { applicationSorts, pageSizes, type ApplicationSearch } from "../search";

const statusOptions = ["PENDING", "APPROVED", "REJECTED"] as const;

function statusField(value: FormDataEntryValue | null): ApplicationSearch["applicationStatus"] {
  return typeof value === "string" && (statusOptions as readonly string[]).includes(value)
    ? (value as ApplicationSearch["applicationStatus"])
    : undefined;
}

function ApplicationFilterForm({
  search,
  onApply,
}: {
  search: ApplicationSearch;
  onApply: (status: ApplicationSearch["applicationStatus"]) => void;
}) {
  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const data = new FormData(event.currentTarget);
    onApply(statusField(data.get("applicationStatus")));
  }

  return (
    <form className="filters" key={JSON.stringify(search)} onSubmit={submit}>
      <label className="field">
        <span>申请状态</span>
        <select name="applicationStatus" defaultValue={search.applicationStatus ?? ""}>
          <option value="">全部</option>
          {statusOptions.map((value) => (
            <option key={value} value={value}>
              {applicationStatusLabels[value]}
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

function ApplicationRows({
  page,
  onPage,
}: {
  page: ApplicationPage;
  onPage: (next: number) => void;
}) {
  return (
    <>
      <div className="table-scroll">
        <table className="table">
          <thead>
            <tr>
              <th scope="col">申请人</th>
              <th scope="col">邮箱</th>
              <th scope="col">来源</th>
              <th scope="col">状态</th>
              <th scope="col">提交时间</th>
              <th scope="col">修订号</th>
              <th scope="col">操作</th>
            </tr>
          </thead>
          <tbody>
            {page.items.map((application) => (
              <tr key={application.applicationId}>
                <td>{application.applicant.displayName}</td>
                <td>{application.applicant.email}</td>
                <td>{applicationSourceLabels[application.source]}</td>
                <td>{applicationStatusLabels[application.applicationStatus]}</td>
                <td>{formatDateTime(application.submittedAt)}</td>
                <td>{application.revision}</td>
                <td>
                  <Link
                    to="/teacher-applications/$applicationId"
                    params={{ applicationId: application.applicationId }}
                    className="link-button"
                  >
                    详情
                  </Link>
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
      <Pagination page={page.page} size={page.size} total={page.total} onPage={onPage} />
    </>
  );
}

export function ApplicationsPage({ search }: { search: ApplicationSearch }) {
  const navigate = useNavigate();
  const applications = useApplications({ ...search });
  const go = (next: Partial<ApplicationSearch>) =>
    void navigate({ to: "/teacher-applications", search: { ...search, ...next } });

  return (
    <section className="panel">
      <div className="panel-heading">
        <h2>教师资格申请</h2>
        <p className="panel-hint">按申请状态筛选，进入详情后批准或带理由驳回。</p>
      </div>
      <ApplicationFilterForm
        search={search}
        onApply={(applicationStatus) => go({ applicationStatus, page: 1 })}
      />
      <ListControls
        size={search.size}
        sort={search.sort}
        sizes={pageSizes}
        sorts={applicationSorts}
        onSize={(size) => go({ page: 1, size })}
        onSort={(sort) => go({ page: 1, sort })}
        sortLabelOf={sortLabel}
      />
      {applications.isPending ? <LoadingScreen label="正在加载申请…" /> : null}
      {applications.isError ? (
        <div className="notice notice-error" role="alert">
          {apiErrorMessage(applications.error, "申请列表加载失败，请重试。")}
          <button type="button" className="link-button" onClick={() => void applications.refetch()}>
            重试
          </button>
        </div>
      ) : null}
      {applications.data && applications.data.items.length === 0 ? (
        <EmptyState>没有符合条件的申请。</EmptyState>
      ) : null}
      {applications.data && applications.data.items.length > 0 ? (
        <ApplicationRows page={applications.data} onPage={(page) => go({ page })} />
      ) : null}
    </section>
  );
}
