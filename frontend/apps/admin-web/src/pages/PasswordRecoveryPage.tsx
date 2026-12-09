import { useQuery, useQueryClient } from "@tanstack/react-query";
import { Link, useNavigate } from "@tanstack/react-router";
import { BackLinkLabel } from "@project2/ui/shell";
import { ApiError, type components } from "@project2/api-client";
import {
  asLimit,
  CodeField,
  emailAddress,
  Field,
  FormProblem,
  NewPasswordFields,
  readPassword,
  submitValues,
  useAction,
  useCooldown,
  useRequestKeys,
  value,
} from "@project2/account-ui";
import { useState, type FormEvent } from "react";
import { api } from "../api";
import { LoadingScreen } from "../components/StatusPanel";
import { entryContextQuery } from "../identity";
import { apiErrorMessage } from "../messages";

type Receipt = { email: string; verificationId: string };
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
          className="back-link"
          aria-label="返回登录"
        >
          <BackLinkLabel />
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
  const action = useAction();
  const cooldown = useCooldown();
  const keys = useRequestKeys();
  const [email, setEmail] = useState("");
  const [receipt, setReceipt] = useState<Receipt>();

  function sendCode() {
    void action.run(
      async () => {
        const address = emailAddress(email);
        const payload = { email: address, purpose: "PASSWORD_RESET" as const };
        const attempt = `reset-request:${address}`;
        const result = await api.account.requestPasswordResetCode(
          payload,
          entry.csrfToken,
          await keys.forAttempt(attempt),
        );
        await keys.clear(attempt);
        const first = result.requests[0];
        if (!first) throw new FormProblem("暂时无法完成验证，请重新发送。");
        setReceipt({ email: address, verificationId: first.verificationId });
        cooldown.start(result.resendAfterSeconds);
        return "验证码发送请求已提交。若该邮箱已注册，请查收邮件。";
      },
      (error) => {
        if (error instanceof ApiError && error.retryAfterSeconds) {
          cooldown.start(error.retryAfterSeconds);
        }
      },
    );
  }

  function submit(event: FormEvent<HTMLFormElement>) {
    const { values } = submitValues(event);
    void action.run(async () => {
      const address = emailAddress(email);
      const password = readPassword(
        values,
        asLimit(entry.limits.passwordMinLength),
        asLimit(entry.limits.passwordMaxLength),
      );
      const reference =
        receipt?.email === address
          ? { verificationId: receipt.verificationId }
          : { email: address };
      const body = { ...reference, code: value(values, "code"), newPassword: password };
      const attempt = `reset:${JSON.stringify(body)}`;
      await api.account.resetPassword(body, entry.csrfToken, await keys.forAttempt(attempt));
      await keys.clear(attempt);
      client.removeQueries({ queryKey: entryContextQuery.queryKey });
      await navigate({ to: "/sign-in", search: { redirect: redirectTo }, replace: true });
      return "密码已重置，请使用新密码登录。";
    });
  }

  const sendLabel =
    cooldown.seconds > 0 ? `${cooldown.seconds} 秒后重发` : receipt ? "重新发送" : "发送验证码";

  return (
    <>
      <p className="lead">验证管理员邮箱后设置新密码。</p>
      <form className="form" onSubmit={submit}>
        <fieldset className="account-fields" disabled={action.busy}>
          <Field
            label="邮箱"
            name="email"
            type="email"
            autoComplete="username"
            value={email}
            onChange={(event) => {
              setEmail(event.target.value);
              setReceipt(undefined);
            }}
            required
          />
          <div className="account-code-row">
            <CodeField />
            <button
              type="button"
              className="button button-secondary"
              disabled={cooldown.seconds > 0}
              onClick={sendCode}
            >
              {sendLabel}
            </button>
          </div>
          <NewPasswordFields
            min={asLimit(entry.limits.passwordMinLength)}
            max={asLimit(entry.limits.passwordMaxLength)}
          />
          <button className="button button-primary button-block">
            {action.busy ? "正在重置…" : "重置密码"}
          </button>
        </fieldset>
      </form>
    </>
  );
}
