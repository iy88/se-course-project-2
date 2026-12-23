import { Link } from "@tanstack/react-router";
import { useEffect, useRef, useState, type FormEvent } from "react";
import { Pagination } from "../components/Pagination";
import { RefreshButton } from "../components/RefreshButton";
import { SortButtons } from "../components/SortButtons";
import { EmptyState, LoadingScreen } from "../components/StatusPanel";
import { AccountAvatar } from "../components/Avatar";
import type { AccountPage } from "../hooks/use-accounts";
import {
  accountStatusLabels,
  fieldLabels,
  formatDateTime,
  qualificationLabels,
  roleLabels,
} from "../labels";
import { apiErrorMessage } from "../messages";
import { pageSizes, type AccountSearch } from "../search";

import { quotaLabels, quotaStates, type Change, type QuotaSelection } from "../features/quota/api";
import { QuotaDialog } from "../features/quota/QuotaDialog";
import { SummaryCells } from "../features/quota/Usage";
import {
  selectedChange,
  summaryBaseline,
  useAccountDirectory,
  type AccountRow,
  type LocalSort,
  type SortField,
} from "./account-directory";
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
  selected: ReadonlySet<string>;
  toggle: (account: AccountRow) => void;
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
      {items.map((account) => {
        const checked = selected.has(account.accountId);
        const baseline = summaryBaseline(account);
        const resetChange = selectedChange(account);
        return (
          <tr key={account.accountId}>
            <td data-field="选择">
              <input
                type="checkbox"
                aria-label={`选择 ${account.email}`}
                disabled={
                  !checked && (account.role === "ADMIN" || !baseline || selected.size >= 100)
                }
                checked={checked}
                onChange={() => toggle(account)}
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
                    disabled={!resetChange}
                    title={resetChange ? undefined : "额度基线不可用"}
                    onClick={() => resetChange && open(resetChange)}
                  >
                    重置额度
                  </button>
                ) : null}
              </div>
            </td>
          </tr>
        );
      })}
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
  const [selection, setSelection] = useState<QuotaSelection | null>(null);
  const viewKey = JSON.stringify({
    size: search.size,
    sort: search.sort,
    query: search.query,
    role: search.role,
    teacherQualificationStatus: search.teacherQualificationStatus,
    accountStatus: search.accountStatus,
    quotaState: search.quotaState,
    hasActiveQuotaWindow: search.hasActiveQuotaWindow,
  });
  const previousView = useRef(viewKey);
  useEffect(() => {
    if (previousView.current !== viewKey) {
      previousView.current = viewKey;
      setSelection(null);
    }
  }, [viewKey]);
  return (
    <AccountDirectory
      key={JSON.stringify(search)}
      search={search}
      selection={selection}
      setSelection={setSelection}
    />
  );
}
function DirectoryNotices({ directory }: { directory: ReturnType<typeof useAccountDirectory> }) {
  return (
    <>
      {directory.receipt ? (
        <p role="status" className="notice">
          {directory.receipt}
        </p>
      ) : null}
      {directory.baselineNotice ? (
        <p role="alert" className="notice notice-error">
          {directory.baselineNotice}
        </p>
      ) : null}
    </>
  );
}

function AccountDirectory({
  search,
  selection,
  setSelection,
}: {
  search: AccountSearch;
  selection: QuotaSelection | null;
  setSelection: (next: QuotaSelection | null) => void;
}) {
  const directory = useAccountDirectory(search, selection, setSelection);
  return (
    <section className="panel budget-panel">
      <DirectoryHeader setChange={directory.setChange} /> <DirectoryNotices directory={directory} />
      {directory.change ? (
        <QuotaDialog
          targets={
            directory.change.scope === "SELECTED"
              ? directory.change.selectedAccounts.map(({ accountId }) =>
                  directory.labelFor(accountId),
                )
              : []
          }
          onStale={() => {
            directory.setChange(undefined);
            directory.refresh();
          }}
          change={directory.change}
          onClose={() => directory.setChange(undefined)}
          onSuccess={(message) => {
            directory.setReceipt(message);
            directory.setBaselineNotice("");
            setSelection(null);
            directory.setChange(undefined);
          }}
        />
      ) : null}
      <AccountFilterForm
        search={search}
        onApply={(values) => directory.go({ ...values, page: 1 })}
        onReset={() =>
          directory.go({
            page: 1,
            query: undefined,
            role: undefined,
            teacherQualificationStatus: undefined,
            accountStatus: undefined,
            quotaState: undefined,
            hasActiveQuotaWindow: undefined,
          })
        }
        onRefresh={directory.refresh}
      />
      <SelectionToolbar
        selection={selection}
        disabled={directory.accounts.isFetching || directory.accounts.isError}
        setChange={directory.setChange}
      />{" "}
      {directory.accounts.isPending ? <LoadingScreen label="正在加载账号…" /> : null}
      {directory.accounts.isError ? (
        <div className="notice notice-error" role="alert">
          {apiErrorMessage(directory.accounts.error, "账号列表加载失败，请重试。")}
          <button
            type="button"
            className="link-button"
            onClick={() => void directory.accounts.refetch()}
          >
            重试
          </button>
        </div>
      ) : null}
      {!directory.accounts.isError &&
      directory.accounts.data &&
      directory.accounts.data.items.length === 0 ? (
        <EmptyState>没有符合条件的账号。</EmptyState>
      ) : null}
      {!directory.accounts.isError &&
      directory.accounts.data &&
      directory.accounts.data.items.length > 0 ? (
        <AccountRows
          selected={directory.selected}
          toggle={directory.toggle}
          open={directory.setChange}
          page={directory.accounts.data}
          sort={directory.sort}
          onSort={directory.changeSort}
          onPage={(page) => directory.go({ page })}
          onSize={(size) => directory.go({ page: 1, size })}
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
  selection,
  disabled,
  setChange,
}: {
  selection: QuotaSelection | null;
  disabled: boolean;
  setChange: (change: Change) => void;
}) {
  const accounts = selection?.accounts ?? [];
  return (
    <div className="budget-toolbar">
      <span className="panel-hint">
        已选 {accounts.length} 人 · 最多 100 人
        {selection
          ? ` · 策略版本 ${selection.expectedPolicyRevision} · 全局重置代次 ${selection.expectedGlobalResetEpoch}`
          : ""}
      </span>
      <button
        className="button"
        type="button"
        disabled={!accounts.length || disabled}
        onClick={() =>
          selection &&
          setChange({
            scope: "SELECTED",
            selectedAccounts: accounts.map(({ accountId, expectedAccountResetEpoch }) => ({
              accountId,
              expectedAccountResetEpoch,
            })),
            expectedPolicyRevision: selection.expectedPolicyRevision,
            expectedGlobalResetEpoch: selection.expectedGlobalResetEpoch,
          })
        }
      >
        重置所选额度
      </button>
    </div>
  );
}
