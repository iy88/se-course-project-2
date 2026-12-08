import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useNavigate } from "@tanstack/react-router";
import { ApiError, type components } from "@project2/api-client";
import { useState, type FormEvent } from "react";
import { api } from "../api";
import { entryContextQuery } from "../identity";
import { AccountCard } from "../components/SiteFrame";
import { LoadingScreen, RetryPanel } from "../components/StatusPanel";
import {
  accountError,
  asLimit,
  CodeField,
  displayName,
  emailAddress,
  Field,
  FormProblem,
  NewPasswordFields,
  RegistrationPasswordFields,
  readPassword,
  submitValues,
  useAction,
  useCooldown,
  useRequestKeys,
  value,
} from "@project2/account-ui";

type EntryMode = "register" | "recover";
type Props = { mode: EntryMode; redirectTo?: string };
const text = {
  register: {
    title: "注册账号",
    intro: "用邮箱创建你的课笺账号。",
    button: "注册",
    done: "registered",
  },
  recover: {
    title: "找回密码",
    intro: "使用账号绑定的邮箱设置新密码。",
    button: "重置密码",
    done: "reset",
  },
} as const;

type EntryContext = components["schemas"]["EntryContext"];
type Receipt = { email: string; verificationId: string };
type RequestKeys = ReturnType<typeof useRequestKeys>;
type ReadyProps = Props & { entry: EntryContext };

export function AccountEntryPage({ mode, redirectTo }: Props) {
  const entry = useQuery(entryContextQuery);
  return (
    <AccountCard returnToLogin={{ redirect: redirectTo }}>
      {entry.isPending ? (
        <LoadingScreen label="正在准备邮箱验证…" />
      ) : entry.isError ? (
        <RetryPanel
          title="暂时无法验证"
          message={accountError(entry.error)}
          actionLabel="重试"
          busy={entry.isFetching}
          onRetry={() => void entry.refetch()}
        />
      ) : (
        <EntryForm key={mode} mode={mode} redirectTo={redirectTo} entry={entry.data} />
      )}
    </AccountCard>
  );
}

async function sendVerification(
  mode: EntryMode,
  address: string,
  csrfToken: string,
  keys: RequestKeys,
) {
  if (mode === "recover") {
    const attempt = `request:${address}`;
    const result = await api.account.requestPasswordResetCode(
      { email: address, purpose: "PASSWORD_RESET" },
      csrfToken,
      await keys.forAttempt(attempt),
    );
    await keys.clear(attempt);
    const item = result.requests[0];
    if (!item) throw new FormProblem("暂时无法完成验证，请重新发送。");
    return {
      seconds: result.resendAfterSeconds,
      receipt: { email: address, verificationId: item.verificationId },
    };
  }
  const result = await api.account.requestEntryCode(
    { email: address, purpose: "REGISTER" },
    csrfToken,
  );
  return { seconds: result.resendAfterSeconds };
}

async function completeEntry(
  mode: EntryMode,
  entry: EntryContext,
  address: string,
  values: FormData,
  receipt: Receipt | undefined,
  keys: RequestKeys,
) {
  const { csrfToken, limits } = entry;
  const code = value(values, "code");
  const password = readPassword(
    values,
    asLimit(limits.passwordMinLength),
    asLimit(limits.passwordMaxLength),
  );
  if (mode === "recover") {
    const reference =
      receipt?.email === address ? { verificationId: receipt.verificationId } : { email: address };
    const body = { ...reference, code, newPassword: password };
    const attempt = `reset:${JSON.stringify(body)}`;
    await api.account.resetPassword(body, csrfToken, await keys.forAttempt(attempt));
    await keys.clear(attempt);
    return;
  }
  const body = {
    email: address,
    verificationCode: code,
    displayName: displayName(value(values, "displayName"), asLimit(limits.displayNameMaxLength)),
    password,
  };
  await api.account.register(body, csrfToken);
}

function useEntryFlow({ mode, redirectTo, entry }: ReadyProps) {
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const action = useAction();
  const cooldown = useCooldown();
  const keys = useRequestKeys();
  const [email, setEmail] = useState("");
  const [receipt, setReceipt] = useState<Receipt>();
  const [sent, setSent] = useState(false);

  function updateEmail(value: string) {
    setEmail(value);
    setReceipt(undefined);
    setSent(false);
  }

  function sendCode() {
    void action.run(
      async () => {
        const result = await sendVerification(
          mode,
          emailAddress(email),
          entry.csrfToken,
          keys,
        ).catch((error: unknown) => {
          if (
            mode === "recover" &&
            error instanceof ApiError &&
            error.code === "EMAIL_VERIFICATION_RATE_LIMITED"
          ) {
            if (error.retryAfterSeconds) cooldown.start(error.retryAfterSeconds);
            throw new FormProblem("暂时无法重发。若已获取验证码，请查收已发送的邮件并继续填写。");
          }
          throw error;
        });
        setReceipt(result.receipt);
        cooldown.start(result.seconds);
        setSent(true);
        return "验证码发送请求已提交。若该邮箱可用，请查收邮件。";
      },
      (error) => {
        if (error instanceof ApiError && error.retryAfterSeconds)
          cooldown.start(error.retryAfterSeconds);
      },
    );
  }

  function submit(event: FormEvent<HTMLFormElement>) {
    const { values } = submitValues(event);
    void action.run(async () => {
      await completeEntry(mode, entry, emailAddress(email), values, receipt, keys);
      queryClient.removeQueries({ queryKey: entryContextQuery.queryKey });
      await navigate({
        to: "/login",
        search: { redirect: redirectTo, notice: text[mode].done },
        replace: true,
      });
    });
  }

  const sendLabel =
    cooldown.seconds > 0 ? `${cooldown.seconds} 秒后重发` : sent ? "重新发送" : "发送验证码";

  return { action, email, updateEmail, sendCode, sendLabel, cooling: cooldown.seconds > 0, submit };
}

function EntryForm(props: ReadyProps) {
  const { mode, entry } = props;
  const { action, email, updateEmail, sendCode, sendLabel, cooling, submit } = useEntryFlow(props);
  const copy = text[mode];
  return (
    <>
      <header className="auth-head">
        <h1>{copy.title}</h1>
        <p className="lead">{copy.intro}</p>
      </header>
      <form className="form" onSubmit={submit}>
        <fieldset disabled={action.busy} className="account-fields">
          <Field
            label="邮箱"
            name="email"
            type="email"
            autoComplete="username"
            value={email}
            onChange={(event) => updateEmail(event.target.value)}
            required
          />
          <div className="account-code-row">
            <CodeField />
            <button
              type="button"
              className="button button-secondary"
              disabled={cooling}
              onClick={sendCode}
            >
              {sendLabel}
            </button>
          </div>
          {mode !== "recover" ? (
            <Field label="昵称" name="displayName" autoComplete="nickname" required />
          ) : null}
          {mode === "recover" ? (
            <NewPasswordFields
              min={asLimit(entry.limits.passwordMinLength)}
              max={asLimit(entry.limits.passwordMaxLength)}
            />
          ) : (
            <RegistrationPasswordFields
              min={asLimit(entry.limits.passwordMinLength)}
              max={asLimit(entry.limits.passwordMaxLength)}
            />
          )}
          <button className="button button-block">{action.busy ? "处理中…" : copy.button}</button>
        </fieldset>
      </form>
    </>
  );
}
