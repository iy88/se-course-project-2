import { Link, useNavigate } from "@tanstack/react-router";
import { useEffect, useMemo, useRef, useState, type FormEvent } from "react";
import { AccountAvatar } from "../components/Avatar";
import { Pagination } from "../components/Pagination";
import { RefreshButton } from "../components/RefreshButton";
import { SortButtons, type SortState } from "../components/SortButtons";
import { EmptyState, LoadingScreen } from "../components/StatusPanel";
import { useApplications, type ApplicationPage } from "../hooks/use-applications";
import { applicationStatusLabels, fieldLabels, formatDateTime } from "../labels";
import { apiErrorMessage } from "../messages";
import { pageSizes, type ApplicationSearch } from "../search";

const statusOptions = ["PENDING", "APPROVED", "REJECTED"] as const;

function statusField(value: FormDataEntryValue | null): ApplicationSearch["applicationStatus"] {
  return typeof value === "string" && (statusOptions as readonly string[]).includes(value)
    ? (value as ApplicationSearch["applicationStatus"])
    : undefined;
}

function ApplicationFilterForm({
  search,
  onApply,
  onRefresh,
}: {
  search: ApplicationSearch;
  onApply: (status: ApplicationSearch["applicationStatus"]) => void;
  onRefresh: () => void;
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
      <RefreshButton onClick={onRefresh} />
    </form>
  );
}

type SortField = "submittedAt";
type LocalSort = SortState<SortField>;

function parseSort(value?: string): LocalSort | undefined {
  const [field, direction] = value?.split(",") ?? [];
  return field === "submittedAt" && (direction === "asc" || direction === "desc")
    ? { field, direction }
    : undefined;
}

function sortToken(sort: LocalSort | undefined): ApplicationSearch["sort"] {
  return sort ? (`${sort.field},${sort.direction}` as ApplicationSearch["sort"]) : undefined;
}

function ApplicationRows({
  page,
  sort,
  onSort,
  onPage,
  onSize,
}: {
  page: ApplicationPage;
  sort?: LocalSort;
  onSort: (next?: LocalSort) => void;
  onPage: (next: number) => void;
  onSize: (next: number) => void;
}) {
  const items = useMemo(() => {
    if (!sort) return page.items;
    return [...page.items].sort((left, right) => {
      const compared = Date.parse(left.submittedAt) - Date.parse(right.submittedAt);
      const directed = sort.direction === "asc" ? compared : -compared;
      return directed || left.applicationId.localeCompare(right.applicationId);
    });
  }, [page.items, sort]);

  return (
    <>
      <div
        className="table-scroll"
        role="region"
        aria-labelledby="applications-table-caption"
        tabIndex={0}
      >
        <table className="table">
          <caption id="applications-table-caption" className="visually-hidden">
            教师资格申请列表
          </caption>
          <thead>
            <tr>
              <th scope="col">{fieldLabels.displayName}</th>
              <th scope="col">{fieldLabels.email}</th>
              <th scope="col">{fieldLabels.applicationStatus}</th>
              <th
                scope="col"
                aria-sort={
                  sort?.field === "submittedAt"
                    ? sort.direction === "asc"
                      ? "ascending"
                      : "descending"
                    : undefined
                }
              >
                <SortButtons
                  field="submittedAt"
                  label={fieldLabels.submittedAt}
                  sort={sort}
                  onSort={onSort}
                />
              </th>
              <th scope="col">{fieldLabels.actions}</th>
            </tr>
          </thead>
          <tbody>
            {items.map((application) => (
              <tr key={application.applicationId}>
                <td>
                  <span className="identity-cell">
                    <AccountAvatar account={application.applicant} />
                    <span>{application.applicant.displayName}</span>
                  </span>
                </td>
                <td>{application.applicant.email}</td>
                <td>{applicationStatusLabels[application.applicationStatus]}</td>
                <td>{formatDateTime(application.submittedAt)}</td>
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
      <Pagination
        page={page.page}
        size={page.size}
        total={page.total}
        onPage={onPage}
        sizes={pageSizes}
        onSize={onSize}
      />
    </>
  );
}

export function ApplicationsPage({ search }: { search: ApplicationSearch }) {
  const navigate = useNavigate();
  const [sort, setSort] = useState(() => parseSort(search.sort));
  const [querySearch, setQuerySearch] = useState<ApplicationSearch>(() => ({ ...search }));
  const [requestRevision, setRequestRevision] = useState(0);
  const latestSearch = useRef(search);
  const queryScope = JSON.stringify({
    page: search.page,
    size: search.size,
    applicationStatus: search.applicationStatus,
  });
  const applications = useApplications({ ...querySearch, requestRevision });

  useEffect(() => {
    latestSearch.current = search;
  }, [search]);
  useEffect(() => setSort(parseSort(search.sort)), [search.sort]);
  useEffect(() => setQuerySearch({ ...latestSearch.current }), [queryScope]);

  const go = (next: Partial<ApplicationSearch>) =>
    void navigate({
      to: "/teacher-applications",
      search: { ...search, sort: sortToken(sort), ...next },
    });
  const refresh = () => {
    const next = { ...search, sort: sortToken(sort) };
    setQuerySearch(next);
    setRequestRevision((revision) => revision + 1);
    void navigate({ to: "/teacher-applications", search: next });
  };
  const changeSort = (next?: LocalSort) => {
    setSort(next);
    const url = new URL(window.location.href);
    const token = sortToken(next);
    if (token) {
      url.searchParams.set("sort", token);
    } else {
      url.searchParams.delete("sort");
    }
    window.history.replaceState(window.history.state, "", url);
  };

  return (
    <section className="panel">
      <div className="panel-heading">
        <h2>教师资格申请</h2>
        <Link to="/invite-teacher" search={{ page: 1, size: 20 }} className="button">
          邀请教师
        </Link>
      </div>
      <p className="panel-hint">按申请状态筛选，进入详情后批准或带理由驳回。</p>
      <ApplicationFilterForm
        search={search}
        onApply={(applicationStatus) => go({ applicationStatus, page: 1 })}
        onRefresh={refresh}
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
        <ApplicationRows
          page={applications.data}
          sort={sort}
          onSort={changeSort}
          onPage={(page) => go({ page })}
          onSize={(size) => go({ page: 1, size })}
        />
      ) : null}
    </section>
  );
}
