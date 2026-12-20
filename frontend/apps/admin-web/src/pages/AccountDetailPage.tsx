import { toast } from "@project2/ui/notifications";
import { NavigationIcon } from "@project2/ui/shell";
import { Link } from "@tanstack/react-router";
import { useState } from "react";
import { AccountAvatar } from "../components/Avatar";
import { LoadingScreen } from "../components/StatusPanel";
import {
  useAccount,
  useAccountStatusChange,
  type AccountRecord,
  type AccountStatusAction,
} from "../hooks/use-accounts";
import {
  accountStatusLabels,
  fieldLabels,
  formatDateTime,
  qualificationLabels,
  roleLabels,
} from "../labels";
import { apiErrorMessage, isConflict } from "../messages";

import { QuotaDetail } from "../features/quota/Usage";
function row(label: string, value: string) {
  return (
    <div className="detail-row">
      <dt>{label}</dt>
      <dd>{value}</dd>
    </div>
  );
}

function avatarRow(account: AccountRecord) {
  return (
    <div className="detail-row">
      <dt>{fieldLabels.avatar}</dt>
      <dd>
        <AccountAvatar account={account} size="detail" />
      </dd>
    </div>
  );
}

function AccountFacts({ account }: { account: AccountRecord }) {
  return (
    <dl className="detail">
      {avatarRow(account)}
      {row(fieldLabels.displayName, account.displayName)}
      {row(fieldLabels.email, account.email)}
      {row(fieldLabels.role, roleLabels[account.role])}
      {row(
        fieldLabels.teacherQualificationStatus,
        qualificationLabels[account.teacherQualificationStatus],
      )}
      {row(fieldLabels.accountStatus, accountStatusLabels[account.accountStatus])}
      {row(fieldLabels.createdAt, formatDateTime(account.createdAt))}
      {row(fieldLabels.updatedAt, formatDateTime(account.updatedAt))}
    </dl>
  );
}

export function AccountDetailPage({ accountId }: { accountId: string }) {
  const account = useAccount(accountId);
  const change = useAccountStatusChange();
  const [reason, setReason] = useState("");
  const [needsRefresh, setNeedsRefresh] = useState(false);

  async function apply(action: AccountStatusAction) {
    const current = account.data;
    if (!current) {
      return;
    }
    setNeedsRefresh(false);
    try {
      await change.mutateAsync({
        accountId: current.accountId,
        action,
        expectedRevision: current.revision,
        reason: reason.trim() === "" ? undefined : reason.trim(),
      });
      setReason("");
      toast.success(action === "disable" ? "已停用该账号。" : "已启用该账号。");
    } catch (failure) {
      toast.error(apiErrorMessage(failure));
      if (isConflict(failure)) {
        setNeedsRefresh(true);
      }
    }
  }

  if (account.isPending) {
    return <LoadingScreen label="正在加载账号…" />;
  }

  if (account.isError) {
    return (
      <section className="panel">
        <h2>账号详情</h2>
        <div className="notice notice-error" role="alert">
          {apiErrorMessage(account.error, "账号详情加载失败，请重试。")}
          <button type="button" className="link-button" onClick={() => void account.refetch()}>
            刷新详情
          </button>
        </div>
      </section>
    );
  }

  const value = account.data;
  const administratorTarget = value.role === "ADMIN";
  return (
    <section className="panel">
      <div className="panel-heading">
        <h2>账号详情</h2>
        <Link
          to="/accounts"
          search={{ page: 1, size: 20 }}
          className="navigation-icon-link back-link"
          aria-label="返回账号列表"
          title="返回账号列表"
        >
          <NavigationIcon name="back" />
        </Link>
      </div>
      <AccountFacts account={value} />
      <QuotaDetail accountId={accountId} key={accountId} />
      {needsRefresh ? (
        <div className="notice notice-error" role="alert">
          <button type="button" className="link-button" onClick={() => void account.refetch()}>
            刷新详情
          </button>
        </div>
      ) : null}
      <div className="filters">
        <label className="field field-wide">
          <span>变更原因（可选，1—500 字）</span>
          <input
            value={reason}
            maxLength={500}
            disabled={administratorTarget}
            onChange={(event) => setReason(event.target.value)}
          />
        </label>
      </div>
      <div className="actions">
        <button
          type="button"
          className="button button-primary"
          disabled={administratorTarget || change.isPending || value.accountStatus === "DISABLED"}
          onClick={() => void apply("disable")}
        >
          停用账号
        </button>
        <button
          type="button"
          className="button"
          disabled={administratorTarget || change.isPending || value.accountStatus === "ENABLED"}
          onClick={() => void apply("enable")}
        >
          启用账号
        </button>
      </div>
    </section>
  );
}
