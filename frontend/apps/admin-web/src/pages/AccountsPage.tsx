import { Link, useNavigate } from "@tanstack/react-router";
import type { FormEvent } from "react";
import { ListControls } from "../components/ListControls";
import { Pagination } from "../components/Pagination";
import { EmptyState, LoadingScreen } from "../components/StatusPanel";
import { useAccounts, type AccountPage } from "../hooks/use-accounts";
import { accountStatusLabels, qualificationLabels, roleLabels, sortLabel } from "../labels";
import { apiErrorMessage } from "../messages";
import { accountSorts, pageSizes, type AccountSearch } from "../search";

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
}: {
  search: AccountSearch;
  onApply: (values: FilterValues) => void;
  onReset: () => void;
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
    </form>
  );
}

function AccountRows({ page, onPage }: { page: AccountPage; onPage: (next: number) => void }) {
  return (
    <>
      <div className="table-scroll">
        <table className="table">
          <thead>
            <tr>
              <th scope="col">邮箱</th>
              <th scope="col">昵称</th>
              <th scope="col">角色</th>
              <th scope="col">教师资格</th>
              <th scope="col">账号状态</th>
              <th scope="col">修订号</th>
              <th scope="col">操作</th>
            </tr>
          </thead>
          <tbody>
            {page.items.map((account) => (
              <tr key={account.accountId}>
                <td>{account.email}</td>
                <td>{account.displayName}</td>
                <td>{roleLabels[account.role]}</td>
                <td>{qualificationLabels[account.teacherQualificationStatus]}</td>
                <td>{accountStatusLabels[account.accountStatus]}</td>
                <td>{account.revision}</td>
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
      <Pagination page={page.page} size={page.size} total={page.total} onPage={onPage} />
    </>
  );
}

export function AccountsPage({ search }: { search: AccountSearch }) {
  const navigate = useNavigate();
  const accounts = useAccounts({ ...search });
  const go = (next: Partial<AccountSearch>) =>
    void navigate({ to: "/accounts", search: { ...search, ...next } });

  return (
    <section className="panel">
      <div className="panel-heading">
        <h2>账号</h2>
        <div className="panel-actions">
          <Link to="/invite-teacher" className="button">
            邀请教师
          </Link>
        </div>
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
      />
      <ListControls
        size={search.size}
        sort={search.sort}
        sizes={pageSizes}
        sorts={accountSorts}
        onSize={(size) => go({ page: 1, size })}
        onSort={(sort) => go({ page: 1, sort })}
        sortLabelOf={sortLabel}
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
        <AccountRows page={accounts.data} onPage={(page) => go({ page })} />
      ) : null}
    </section>
  );
}
