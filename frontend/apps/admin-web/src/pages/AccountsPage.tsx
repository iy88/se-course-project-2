import { Link, useNavigate } from "@tanstack/react-router";
import { useState, type FormEvent } from "react";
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

import { quotaLabels, quotaStates, type Change } from "../features/quota/api";
import { QuotaDialog } from "../features/quota/QuotaDialog";
import { SummaryCells } from "../features/quota/Usage";
const roleOptions = ["STUDENT", "TEACHER", "ADMIN"] as const;
const qualificationOptions = ["NONE", "PENDING", "APPROVED", "REJECTED"] as const;
const accountStatusOptions = ["ENABLED", "DISABLED"] as const;

type FilterValues = Pick<
  AccountSearch,
  | "query"
  | "role"
  | "teacherQualificationStatus"
  | "accountStatus"
  | "quotaState"
  | "hasActiveQuotaWindow"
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
      quotaState: selectField(data.get("quotaState"), quotaStates),
      hasActiveQuotaWindow: selectField(data.get("hasActiveQuotaWindow"), [
        "true",
        "false",
      ] as const),
      accountStatus: selectField(data.get("accountStatus"), accountStatusOptions),
    });
  }

  return (
    <form className="filters" key={JSON.stringify(search)} onSubmit={submit}>
      <label className="field">
        <span>昵称或邮箱</span>
        <input minLength={2} name="query" defaultValue={search.query ?? ""} />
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
      <QuotaFilters search={search} />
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

type SortField = "displayName" | "createdAt" | "lastActivityAt" | "sevenDayUsed" | "fiveHourUsed";
type LocalSort = SortState<SortField>;

function parseSort(value?: string): LocalSort | undefined {
  const [field, direction] = value?.split(",") ?? [];
  return (field === "displayName" ||
    field === "createdAt" ||
    field === "lastActivityAt" ||
    field === "sevenDayUsed" ||
    field === "fiveHourUsed") &&
    (direction === "asc" || direction === "desc")
    ? { field, direction }
    : undefined;
}

function sortToken(sort: LocalSort | undefined): AccountSearch["sort"] {
  return sort ? (`${sort.field},${sort.direction}` as AccountSearch["sort"]) : undefined;
}

function ariaSort(sort: LocalSort | undefined, field: SortField) {
  if (sort?.field !== field) return undefined;
  return sort.direction === "asc" ? "ascending" : "descending";
}

function AccountTableHead({
  sort,
  onSort,
}: {
  sort?: LocalSort;
  onSort: (next?: LocalSort) => void;
}) {
  return (
    <thead>
      <tr>
        <th scope="col">选择</th>
        <th scope="col" aria-sort={ariaSort(sort, "displayName")}>
          <SortButtons
            field="displayName"
            label={fieldLabels.displayName}
            sort={sort}
            onSort={onSort}
          />
        </th>

        <th scope="col">{fieldLabels.role}</th>

        <th scope="col">{fieldLabels.accountStatus}</th>
        <th scope="col">额度状态</th>
        {(
          [
            ["fiveHourUsed", "5 小时"],
            ["sevenDayUsed", "7 天"],
            ["lastActivityAt", "最近使用"],
          ] as const
        ).map(([field, label]) => (
          <th key={field} scope="col" aria-sort={ariaSort(sort, field)}>
            <SortButtons field={field} label={label} sort={sort} onSort={onSort} />
          </th>
        ))}
        <th scope="col" aria-sort={ariaSort(sort, "createdAt")}>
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
  );
}

type Selection = {
  selected: string[];
  toggle: (id: string) => void;
  open: (change: Change) => void;
};
function AccountTableBody({
  items,
  selected,
  toggle,
  open,
}: Selection & { items: AccountPage["items"] }) {
  return (
    <tbody>
      {items.map((account) => (
        <tr key={account.accountId}>
          <td data-field="选择">
            <input
              type="checkbox"
              aria-label={`选择 ${account.email}`}
              disabled={
                account.role === "ADMIN" ||
                (!selected.includes(account.accountId) && selected.length >= 100)
              }
              checked={selected.includes(account.accountId)}
              onChange={() => toggle(account.accountId)}
            />
          </td>
          <td data-field="账号">
            <span className="identity-cell">
              <AccountAvatar account={account} />
              <span>{account.displayName}</span>
            </span>
            <small>{account.email}</small>
          </td>
          <td data-field="角色与资格">
            {roleLabels[account.role]}
            <small>{qualificationLabels[account.teacherQualificationStatus]}</small>
          </td>
          <td data-field="账号状态">{accountStatusLabels[account.accountStatus]}</td>
          <SummaryCells summary={account.quotaSummary} />
          <td data-field="创建时间">{formatDateTime(account.createdAt)}</td>
          <td data-field="操作">
            <div className="budget-actions">
              <Link
                to="/accounts/$accountId"
                params={{ accountId: account.accountId }}
                className="link-button"
              >
                详情
              </Link>
              {account.role !== "ADMIN" ? (
                <button
                  className="link-button"
                  type="button"
                  onClick={() => open({ scope: "SELECTED", accountIds: [account.accountId] })}
                >
                  重置额度
                </button>
              ) : null}
            </div>
          </td>
        </tr>
      ))}
    </tbody>
  );
}

function AccountRows({
  page,
  sort,
  onSort,
  onPage,
  onSize,
  ...selection
}: Selection & {
  page: AccountPage;
  sort?: LocalSort;
  onSort: (next?: LocalSort) => void;
  onPage: (next: number) => void;
  onSize: (next: number) => void;
}) {
  return (
    <>
      <div
        className="table-scroll budget-list"
        role="region"
        aria-labelledby="accounts-table-caption"
        tabIndex={0}
      >
        <table className="table">
          <caption id="accounts-table-caption" className="visually-hidden">
            账号列表
          </caption>
          <AccountTableHead sort={sort} onSort={onSort} />
          <AccountTableBody items={page.items} {...selection} />
        </table>
      </div>
      <Pagination
        page={page.page}
        size={page.size}
        total={page.total}
        onPage={onPage}
        sizes={[...pageSizes, 100]}
        onSize={onSize}
      />
    </>
  );
}

export function AccountsPage({ search }: { search: AccountSearch }) {
  return <AccountDirectory key={JSON.stringify(search)} search={search} />;
}
function AccountDirectory({ search }: { search: AccountSearch }) {
  const navigate = useNavigate();
  const sort = parseSort(search.sort);
  const accounts = useAccounts(search);
  const [selection, setSelection] = useState<string[]>([]);
  const [change, setChange] = useState<Change>();
  const [receipt, setReceipt] = useState("");
  const selected = selection.filter((id) =>
    accounts.data?.items.some((a) => a.accountId === id && a.role !== "ADMIN"),
  );
  const toggle = (id: string) =>
    setSelection(
      selected.includes(id) ? selected.filter((item) => item !== id) : [...selected, id],
    );
  const go = (next: Partial<AccountSearch>) =>
    void navigate({ to: "/accounts", search: { ...search, ...next } });
  const refresh = () => {
    setSelection([]);
    void accounts.refetch();
  };
  const changeSort = (next?: LocalSort) => go({ sort: sortToken(next), page: 1 });
  return (
    <section className="panel budget-panel">
      <DirectoryHeader setChange={setChange} />{" "}
      {receipt ? (
        <p role="status" className="notice">
          {receipt}
        </p>
      ) : null}
      {change ? (
        <QuotaDialog
          targets={
            change.scope === "SELECTED"
              ? change.accountIds.map(
                  (id) => accounts.data?.items.find((item) => item.accountId === id)?.email ?? id,
                )
              : []
          }
          onStale={() => {
            setChange(undefined);
            refresh();
          }}
          change={change}
          onClose={() => setChange(undefined)}
          onSuccess={(message) => {
            setReceipt(message);
            setSelection([]);
            setChange(undefined);
          }}
        />
      ) : null}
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
            quotaState: undefined,
            hasActiveQuotaWindow: undefined,
          })
        }
        onRefresh={refresh}
      />
      <SelectionToolbar
        selected={selected}
        disabled={accounts.isFetching || accounts.isError}
        setChange={setChange}
      />{" "}
      {accounts.isPending ? <LoadingScreen label="正在加载账号…" /> : null}
      {accounts.isError ? (
        <div className="notice notice-error" role="alert">
          {apiErrorMessage(accounts.error, "账号列表加载失败，请重试。")}
          <button type="button" className="link-button" onClick={() => void accounts.refetch()}>
            重试
          </button>
        </div>
      ) : null}
      {!accounts.isError && accounts.data && accounts.data.items.length === 0 ? (
        <EmptyState>没有符合条件的账号。</EmptyState>
      ) : null}
      {!accounts.isError && accounts.data && accounts.data.items.length > 0 ? (
        <AccountRows
          selected={selected}
          toggle={toggle}
          open={setChange}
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

function QuotaFilters({ search }: { search: AccountSearch }) {
  return (
    <>
      <label className="field">
        额度状态
        <select name="quotaState" defaultValue={search.quotaState ?? ""}>
          <option value="">全部</option>
          {quotaStates.map((v) => (
            <option key={v} value={v}>
              {quotaLabels[v]}
            </option>
          ))}
        </select>
      </label>
      <label className="field">
        活动窗口
        <select name="hasActiveQuotaWindow" defaultValue={search.hasActiveQuotaWindow ?? ""}>
          <option value="">全部</option>
          <option value="true">有活动窗口</option>
          <option value="false">无活动窗口</option>
        </select>
      </label>
    </>
  );
}

function DirectoryHeader({ setChange }: { setChange: (change: Change) => void }) {
  return (
    <div className="panel-heading">
      <h2>账号</h2>
      <div className="budget-actions">
        <button type="button" className="button" onClick={() => setChange({ scope: "POLICY" })}>
          额度策略
        </button>
        <button type="button" className="button" onClick={() => setChange({ scope: "ALL" })}>
          重置全部额度
        </button>
      </div>
    </div>
  );
}

function SelectionToolbar({
  selected,
  disabled,
  setChange,
}: {
  selected: string[];
  disabled: boolean;
  setChange: (change: Change) => void;
}) {
  return (
    <div className="budget-toolbar">
      <span className="panel-hint">已选 {selected.length} 人 · 仅限本页</span>
      <button
        className="button"
        type="button"
        disabled={!selected.length || disabled}
        onClick={() => setChange({ scope: "SELECTED", accountIds: selected })}
      >
        重置所选额度
      </button>
    </div>
  );
}
