import { useQuery, useQueryClient } from "@tanstack/react-query";
import { Link, useNavigate } from "@tanstack/react-router";
import { NavigationIcon } from "@project2/ui/shell";
import type { components } from "@project2/api-client";
import { PasswordRecoveryForm } from "@project2/account-ui";
import { api } from "../api";
import { LoadingScreen } from "../components/StatusPanel";
import { entryContextQuery } from "../identity";
import { apiErrorMessage } from "../messages";

type EntryContext = components["schemas"]["EntryContext"];

export function PasswordRecoveryPage({ redirectTo }: { redirectTo?: string }) {
  const entry = useQuery(entryContextQuery);
  return (
    <section className="panel panel-narrow">
      <div className="account-heading-row">
        <h2>找回密码</h2>
        <Link
          to="/sign-in"
          search={{ redirect: redirectTo }}
          className="navigation-icon-link back-link"
          aria-label="返回登录"
          title="返回登录"
        >
          <NavigationIcon name="back" />
        </Link>
      </div>
      {entry.isPending ? (
        <LoadingScreen label="正在准备找回密码…" />
      ) : entry.isError ? (
        <div className="notice notice-error" role="alert">
          {apiErrorMessage(entry.error, "找回密码暂不可用，请稍后重试。")}
          <button type="button" className="link-button" onClick={() => void entry.refetch()}>
            重试
          </button>
        </div>
      ) : (
        <RecoveryForm entry={entry.data} redirectTo={redirectTo} />
      )}
    </section>
  );
}

function RecoveryForm({ entry, redirectTo }: { entry: EntryContext; redirectTo?: string }) {
  const navigate = useNavigate();
  const client = useQueryClient();
  return (
    <>
      <p className="lead">验证管理员邮箱后设置新密码。</p>
      <PasswordRecoveryForm
        api={api.account}
        entry={entry}
        sentMessage="验证码发送请求已提交。若该邮箱已注册，请查收邮件。"
        submitClassName="button button-primary button-block"
        busyLabel="正在重置…"
        onComplete={async () => {
          client.removeQueries({ queryKey: entryContextQuery.queryKey });
          await navigate({ to: "/sign-in", search: { redirect: redirectTo }, replace: true });
          return "密码已重置，请使用新密码登录。";
        }}
      />
    </>
  );
}
