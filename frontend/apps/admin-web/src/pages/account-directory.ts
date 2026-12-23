import { useNavigate } from "@tanstack/react-router";
import { useState } from "react";
import type { SortState } from "../components/SortButtons";
import type { Change, QuotaSelection } from "../features/quota/api";
import { useAccounts, type AccountPage } from "../hooks/use-accounts";
import type { AccountSearch } from "../search";

export type AccountRow = AccountPage["items"][number];
export type SortField =
  | "displayName"
  | "createdAt"
  | "lastActivityAt"
  | "sevenDayUsed"
  | "fiveHourUsed";
export type LocalSort = SortState<SortField>;

export function summaryBaseline(account: AccountRow) {
  const summary = account.quotaSummary;
  if (!summary) return null;
  const { policyRevision, globalResetEpoch, accountResetEpoch } = summary;
  if (
    ![policyRevision, globalResetEpoch, accountResetEpoch].every(
      (value) => Number.isSafeInteger(value) && value >= 1,
    )
  ) {
    return null;
  }
  return { policyRevision, globalResetEpoch, accountResetEpoch };
}

export function selectedChange(account: AccountRow): Change | null {
  if (account.role === "ADMIN") return null;
  const baseline = summaryBaseline(account);
  if (!baseline) return null;
  return {
    scope: "SELECTED",
    selectedAccounts: [
      {
        accountId: account.accountId,
        expectedAccountResetEpoch: baseline.accountResetEpoch,
      },
    ],
    expectedPolicyRevision: baseline.policyRevision,
    expectedGlobalResetEpoch: baseline.globalResetEpoch,
  };
}

export function parseSort(value?: string): LocalSort | undefined {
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

export function sortToken(sort: LocalSort | undefined): AccountSearch["sort"] {
  return sort ? (`${sort.field},${sort.direction}` as AccountSearch["sort"]) : undefined;
}

export function useAccountDirectory(
  search: AccountSearch,
  selection: QuotaSelection | null,
  setSelection: (next: QuotaSelection | null) => void,
) {
  const navigate = useNavigate();
  const sort = parseSort(search.sort);
  const accounts = useAccounts(search);
  const [baselineNotice, setBaselineNotice] = useState("");
  const [change, setChange] = useState<Change>();
  const [receipt, setReceipt] = useState("");
  const selected = new Set(selection?.accounts.map((account) => account.accountId) ?? []);
  const toggle = (account: AccountRow) => {
    setBaselineNotice("");
    const current = selection;
    if (current?.accounts.some((item) => item.accountId === account.accountId)) {
      const remaining = current.accounts.filter((item) => item.accountId !== account.accountId);
      setSelection(remaining.length === 0 ? null : { ...current, accounts: remaining });
      return;
    }
    if ((current?.accounts.length ?? 0) >= 100 || account.role === "ADMIN") return;
    const baseline = summaryBaseline(account);
    if (!baseline) {
      setBaselineNotice("该账号缺少额度基线，请刷新后重试。");
      return;
    }
    if (
      current &&
      (current.expectedPolicyRevision !== baseline.policyRevision ||
        current.expectedGlobalResetEpoch !== baseline.globalResetEpoch)
    ) {
      setBaselineNotice("额度基线已变化，当前选择未变更。请刷新后重新选择。");
      return;
    }
    const entry = {
      accountId: account.accountId,
      expectedAccountResetEpoch: baseline.accountResetEpoch,
      email: account.email,
    };
    if (!current) {
      setSelection({
        expectedPolicyRevision: baseline.policyRevision,
        expectedGlobalResetEpoch: baseline.globalResetEpoch,
        accounts: [entry],
      });
    } else {
      setSelection({ ...current, accounts: [...current.accounts, entry] });
    }
  };
  const go = (next: Partial<AccountSearch>) => {
    if (Object.keys(next).some((key) => key !== "page")) {
      setSelection(null);
      setBaselineNotice("");
    }
    void navigate({ to: "/accounts", search: { ...search, ...next } });
  };
  const refresh = () => {
    setSelection(null);
    setBaselineNotice("");
    void accounts.refetch();
  };
  const changeSort = (next?: LocalSort) => go({ sort: sortToken(next), page: 1 });
  const labelFor = (accountId: string) =>
    selection?.accounts.find((item) => item.accountId === accountId)?.email ??
    accounts.data?.items.find((item) => item.accountId === accountId)?.email ??
    accountId;
  return {
    accounts,
    sort,
    baselineNotice,
    change,
    receipt,
    setChange,
    setBaselineNotice,
    setReceipt,
    selected,
    toggle,
    go,
    refresh,
    changeSort,
    labelFor,
  };
}
