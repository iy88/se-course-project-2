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
  PasswordRecoveryForm,
  RegistrationPasswordFields,
  readPassword,
  submitValues,
  useAction,
  useCooldown,
  value,
} from "@project2/account-ui";

type EntryMode = "register" | "recover";
type Props = { mode: EntryMode; redirectTo?: string };
const text = {
  register: {
    title: "注册账号",
    intro: "用邮箱创建你的课笺账号。",
    done: "registered",
  },
  recover: {
    title: "找回密码",
    intro: "使用账号绑定的邮箱设置新密码。",
    done: "reset",
  },
} as const;

type EntryContext = components["schemas"]["EntryContext"];
export function AccountEntryPage({ mode, redirectTo }: Props) {
  const entry = useQuery(entryContextQuery);
  const navigate = useNavigate();
  const queryClient = useQueryClient();

  async function complete() {
    queryClient.removeQueries({ queryKey: entryContextQuery.queryKey });
    await navigate({
      to: "/login",
      search: { redirect: redirectTo, notice: text[mode].done },
      replace: true,
    });
  }
  return (
    <AccountCard heading={text[mode]} returnToLogin={{ redirect: redirectTo }}>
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
      ) : mode === "recover" ? (
        <PasswordRecoveryForm
          api={api.account}
          entry={entry.data}
          sentMessage="验证码发送请求已提交。若该邮箱可用，请查收邮件。"
          submitClassName="button button-block"
          busyLabel="处理中…"
          onComplete={complete}
        />
      ) : (
        <RegistrationForm entry={entry.data} onComplete={complete} />
      )}
    </AccountCard>
  );
}

function RegistrationForm({
  entry,
  onComplete,
}: {
  entry: EntryContext;
  onComplete: () => Promise<void>;
}) {
  const action = useAction();
  const cooldown = useCooldown();
  const [email, setEmail] = useState("");
  const [sent, setSent] = useState(false);

  function updateEmail(value: string) {
    setEmail(value);
    setSent(false);
  }

  function sendCode() {
    void action.run(
      async () => {
        const result = await api.account.requestEntryCode(
          { email: emailAddress(email), purpose: "REGISTER" },
          entry.csrfToken,
        );
        cooldown.start(result.resendAfterSeconds);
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
      const { csrfToken, limits } = entry;
      await api.account.register(
        {
          email: emailAddress(email),
          verificationCode: value(values, "code"),
          displayName: displayName(
            value(values, "displayName"),
            asLimit(limits.displayNameMaxLength),
          ),
          password: readPassword(
            values,
            asLimit(limits.passwordMinLength),
            asLimit(limits.passwordMaxLength),
          ),
        },
        csrfToken,
      );
      await onComplete();
    });
  }

  const sendLabel =
    cooldown.seconds > 0 ? `${cooldown.seconds} 秒后重发` : sent ? "重新发送" : "发送验证码";

  return (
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
            disabled={cooldown.seconds > 0}
            onClick={sendCode}
          >
            {sendLabel}
          </button>
        </div>
        <Field label="昵称" name="displayName" autoComplete="nickname" required />
        <RegistrationPasswordFields
          min={asLimit(entry.limits.passwordMinLength)}
          max={asLimit(entry.limits.passwordMaxLength)}
        />
        <button className="button button-block">{action.busy ? "处理中…" : "注册"}</button>
      </fieldset>
    </form>
  );
}
