import { Link } from "@tanstack/react-router";
import { useState } from "react";
import { useNotify } from "../components/Notification";
import { LoadingScreen } from "../components/StatusPanel";
import {
  useAccount,
  useAccountStatusChange,
  type AccountRecord,
  type AccountStatusAction,
} from "../hooks/use-accounts";
import {
  accessLevelLabels,
  accountStatusLabels,
  formatDateTime,
  qualificationLabels,
  roleLabels,
} from "../labels";
import { apiErrorMessage, isConflict } from "../messages";

function row(label: string, value: string) {
  return (
    <div className="detail-row">
      <dt>{label}</dt>
      <dd>{value}</dd>
    </div>
  );
}

function AccountFacts({ account }: { account: AccountRecord }) {
  return (
    <dl className="detail">
      {row("邮箱", account.email)}
      {row("昵称", account.displayName)}
      {row("角色", roleLabels[account.role])}
      {row("教师资格", qualificationLabels[account.teacherQualificationStatus])}
      {row("账号状态", accountStatusLabels[account.accountStatus])}
      {row("权限层级", accessLevelLabels[account.accessLevel])}
      {row("修订号", String(account.revision))}
      {row("创建时间", formatDateTime(account.createdAt))}
      {row("更新时间", formatDateTime(account.updatedAt))}
    </dl>
  );
}

export function AccountDetailPage({ accountId }: { accountId: string }) {
  const account = useAccount(accountId);
  const change = useAccountStatusChange();
  const notify = useNotify();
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
      notify("info", action === "disable" ? "已停用该账号。" : "已启用该账号。");
    } catch (failure) {
      notify("error", apiErrorMessage(failure));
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
  return (
    <section className="panel">
      <div className="panel-heading">
        <h2>账号详情</h2>
        <Link
          to="/accounts"
          search={{ page: 1, size: 20, sort: "createdAt,desc" }}
          className="link"
        >
          返回账号列表
        </Link>
      </div>
      <AccountFacts account={value} />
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
            onChange={(event) => setReason(event.target.value)}
          />
        </label>
      </div>
      <div className="actions">
        <button
          type="button"
          className="button button-primary"
          disabled={change.isPending || value.accountStatus === "DISABLED"}
          onClick={() => void apply("disable")}
        >
          停用账号
        </button>
        <button
          type="button"
          className="button"
          disabled={change.isPending || value.accountStatus === "ENABLED"}
          onClick={() => void apply("enable")}
        >
          启用账号
        </button>
      </div>
    </section>
  );
}
