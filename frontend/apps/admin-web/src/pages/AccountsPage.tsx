import { Link, useNavigate } from "@tanstack/react-router";
import { useEffect, useMemo, useRef, useState, type FormEvent } from "react";
import { Pagination } from "../components/Pagination";
import { RefreshButton } from "../components/RefreshButton";
import { SortButtons, type SortState } from "../components/SortButtons";
import { EmptyState, LoadingScreen } from "../components/StatusPanel";
import { AccountAvatar } from "../components/Avatar";
import { useAccounts, type AccountPage } from "../hooks/use-accounts";
import {
  accountStatusLabels,
  fieldLabels,
  formatDateTime,
  qualificationLabels,
  roleLabels,
} from "../labels";
import { apiErrorMessage } from "../messages";
import { pageSizes, type AccountSearch } from "../search";

const roleOptions = ["STUDENT", "TEACHER", "ADMIN"] as const;
const qualificationOptions = ["NONE", "PENDING", "APPROVED", "REJECTED"] as const;
const accountStatusOptions = ["ENABLED", "DISABLED"] as const;

type FilterValues = Pick<
  AccountSearch,
  "query" | "role" | "teacherQualificationStatus" | "accountStatus"
>;

function textField(value: FormDataEntryValue | null): string | undefined {
  const text = typeof value === "string" ? value.trim() : "";
  return text === "" ? undefined : text;
}

function selectField<T extends string>(
  value: FormDataEntryValue | null,
  allowed: readonly T[],
): T | undefined {
  return typeof value === "string" && (allowed as readonly string[]).includes(value)
    ? (value as T)
    : undefined;
}

function AccountFilterForm({
  search,
  onApply,
  onReset,
  onRefresh,
}: {
  search: AccountSearch;
  onApply: (values: FilterValues) => void;
  onReset: () => void;
  onRefresh: () => void;
}) {
  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const data = new FormData(event.currentTarget);
    onApply({
      query: textField(data.get("query")),
      role: selectField(data.get("role"), roleOptions),
      teacherQualificationStatus: selectField(
        data.get("teacherQualificationStatus"),
        qualificationOptions,
      ),
      accountStatus: selectField(data.get("accountStatus"), accountStatusOptions),
    });
  }

  return (
    <form className="filters" key={JSON.stringify(search)} onSubmit={submit}>
      <label className="field">
        <span>昵称或邮箱</span>
        <input name="query" defaultValue={search.query ?? ""} />
      </label>
      <label className="field">
        <span>角色</span>
        <select name="role" defaultValue={search.role ?? ""}>
          <option value="">全部</option>
          {roleOptions.map((value) => (
            <option key={value} value={value}>
              {roleLabels[value]}
            </option>
          ))}
        </select>
      </label>
      <label className="field">
        <span>教师资格</span>
        <select
          name="teacherQualificationStatus"
          defaultValue={search.teacherQualificationStatus ?? ""}
        >
          <option value="">全部</option>
          {qualificationOptions.map((value) => (
            <option key={value} value={value}>
              {qualificationLabels[value]}
            </option>
          ))}
        </select>
      </label>
      <label className="field">
        <span>账号状态</span>
        <select name="accountStatus" defaultValue={search.accountStatus ?? ""}>
          <option value="">全部</option>
          {accountStatusOptions.map((value) => (
            <option key={value} value={value}>
              {accountStatusLabels[value]}
            </option>
          ))}
        </select>
      </label>
      <div className="filters-actions">
        <button type="submit" className="button button-primary">
          查询
        </button>
        <button type="button" className="button" onClick={onReset}>
          重置
        </button>
      </div>
      <RefreshButton onClick={onRefresh} />
    </form>
  );
}

type SortField = "displayName" | "createdAt";
type LocalSort = SortState<SortField>;

function parseSort(value?: string): LocalSort | undefined {
  const [field, direction] = value?.split(",") ?? [];
  return (field === "displayName" || field === "createdAt") &&
    (direction === "asc" || direction === "desc")
    ? { field, direction }
    : undefined;
}

function sortToken(sort: LocalSort | undefined): AccountSearch["sort"] {
  return sort ? (`${sort.field},${sort.direction}` as AccountSearch["sort"]) : undefined;
}

function AccountRows({
  page,
  sort,
  onSort,
  onPage,
  onSize,
}: {
  page: AccountPage;
  sort?: LocalSort;
  onSort: (next?: LocalSort) => void;
  onPage: (next: number) => void;
  onSize: (next: number) => void;
}) {
  const items = useMemo(() => {
    if (!sort) return page.items;
    return [...page.items].sort((left, right) => {
      const compared =
        sort.field === "createdAt"
          ? Date.parse(left.createdAt) - Date.parse(right.createdAt)
          : left.displayName.localeCompare(right.displayName, "zh-CN");
      const directed = sort.direction === "asc" ? compared : -compared;
      return directed || left.accountId.localeCompare(right.accountId);
    });
  }, [page.items, sort]);
  return (
    <>
      <div
        className="table-scroll"
        role="region"
        aria-labelledby="accounts-table-caption"
        tabIndex={0}
      >
        <table className="table">
          <caption id="accounts-table-caption" className="visually-hidden">
            账号列表
          </caption>
          <thead>
            <tr>
              <th
                scope="col"
                aria-sort={
                  sort?.field === "displayName"
                    ? sort.direction === "asc"
                      ? "ascending"
                      : "descending"
                    : undefined
                }
              >
                <SortButtons
                  field="displayName"
                  label={fieldLabels.displayName}
                  sort={sort}
                  onSort={onSort}
                />
              </th>
              <th scope="col">{fieldLabels.email}</th>
              <th scope="col">{fieldLabels.role}</th>
              <th scope="col">{fieldLabels.teacherQualificationStatus}</th>
              <th scope="col">{fieldLabels.accountStatus}</th>
              <th
                scope="col"
                aria-sort={
                  sort?.field === "createdAt"
                    ? sort.direction === "asc"
                      ? "ascending"
                      : "descending"
                    : undefined
                }
              >
                <SortButtons
                  field="createdAt"
                  label={fieldLabels.createdAt}
                  sort={sort}
                  onSort={onSort}
                />
              </th>
              <th scope="col">{fieldLabels.actions}</th>
            </tr>
          </thead>
          <tbody>
            {items.map((account) => (
              <tr key={account.accountId}>
                <td>
                  <span className="identity-cell">
                    <AccountAvatar account={account} />
                    <span>{account.displayName}</span>
                  </span>
                </td>
                <td>{account.email}</td>
                <td>{roleLabels[account.role]}</td>
                <td>{qualificationLabels[account.teacherQualificationStatus]}</td>
                <td>{accountStatusLabels[account.accountStatus]}</td>
                <td>{formatDateTime(account.createdAt)}</td>
                <td>
                  <Link
                    to="/accounts/$accountId"
                    params={{ accountId: account.accountId }}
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

export function AccountsPage({ search }: { search: AccountSearch }) {
  const navigate = useNavigate();
  const [sort, setSort] = useState(() => parseSort(search.sort));
  const [querySearch, setQuerySearch] = useState<AccountSearch>(() => ({ ...search }));
  const [requestRevision, setRequestRevision] = useState(0);
  const latestSearch = useRef(search);
  // Local sorting updates the address without changing the query already loaded from the server.
  const queryScope = JSON.stringify({
    page: search.page,
    size: search.size,
    query: search.query,
    role: search.role,
    teacherQualificationStatus: search.teacherQualificationStatus,
    accountStatus: search.accountStatus,
  });
  const accounts = useAccounts({ ...querySearch, requestRevision });
  useEffect(() => {
    latestSearch.current = search;
  }, [search]);
  useEffect(() => setSort(parseSort(search.sort)), [search.sort]);
  useEffect(() => setQuerySearch({ ...latestSearch.current }), [queryScope]);
  const go = (next: Partial<AccountSearch>) =>
    void navigate({
      to: "/accounts",
      search: { ...search, sort: sortToken(sort), ...next },
    });
  const refresh = () => {
    const next = { ...search, sort: sortToken(sort) };
    setQuerySearch(next);
    setRequestRevision((revision) => revision + 1);
    void navigate({ to: "/accounts", search: next });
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
        <h2>账号</h2>
      </div>
      <p className="panel-hint">按昵称或邮箱、角色、教师资格和账号状态筛选。</p>
      <AccountFilterForm
        search={search}
        onApply={(values) => go({ ...values, page: 1 })}
        onReset={() =>
          go({
            page: 1,
            query: undefined,
            role: undefined,
            teacherQualificationStatus: undefined,
            accountStatus: undefined,
          })
        }
        onRefresh={refresh}
      />
      {accounts.isPending ? <LoadingScreen label="正在加载账号…" /> : null}
      {accounts.isError ? (
        <div className="notice notice-error" role="alert">
          {apiErrorMessage(accounts.error, "账号列表加载失败，请重试。")}
          <button type="button" className="link-button" onClick={() => void accounts.refetch()}>
            重试
          </button>
        </div>
      ) : null}
      {accounts.data && accounts.data.items.length === 0 ? (
        <EmptyState>没有符合条件的账号。</EmptyState>
      ) : null}
      {accounts.data && accounts.data.items.length > 0 ? (
        <AccountRows
          page={accounts.data}
          sort={sort}
          onSort={changeSort}
          onPage={(page) => go({ page })}
          onSize={(size) => go({ page: 1, size })}
        />
      ) : null}
    </section>
  );
}
