import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useNavigate, useRouterState } from "@tanstack/react-router";
import { ApiError, type components } from "@project2/api-client";
import { useEffect, useState, type FormEvent } from "react";
import { api } from "../api";
import { AccountCard } from "../components/SiteFrame";
import { LoadingScreen, RetryPanel } from "../components/StatusPanel";
import {
  accountError,
  asLimit,
  displayName,
  emailAddress,
  Field,
  FormProblem,
  readPassword,
  RegistrationPasswordFields,
  submitValues,
  useAction,
  useCooldown,
  value,
} from "../features/account/form";
import { entryContextQuery } from "../identity";

type EntryContext = components["schemas"]["EntryContext"];

function parseToken(token?: string) {
  return token && /^[A-Za-z0-9_-]{43}$/u.test(token) ? token : undefined;
}

function useActivationToken(incomingToken?: string) {
  const navigate = useNavigate();
  const search = useRouterState({
    select: ({ location }) =>
      location.pathname.replace(/\/$/u, "") === "/activate" ? location.searchStr : "",
  });
  const [token, setToken] = useState(() => parseToken(incomingToken));

  useEffect(() => {
    if (!search) return;
    setToken(parseToken(incomingToken));
    // Keep the credential in this component until the user leaves the activation page.
    void navigate({ to: "/activate", search: {}, replace: true, resetScroll: false });
  }, [incomingToken, navigate, search]);

  return token;
}

export function TeacherActivationPage({ incomingToken }: { incomingToken?: string }) {
  const token = useActivationToken(incomingToken);
  const entry = useQuery(entryContextQuery);

  return (
    <AccountCard returnToLogin={{}}>
      <header className="auth-head">
        <h1>激活教师账号</h1>
        <p className="lead">
          {token ? "设置昵称和密码，即可开通教师账号。" : "请从邀请邮件打开激活链接。"}
        </p>
      </header>
      {entry.isPending ? (
        <LoadingScreen label="正在准备激活…" />
      ) : entry.isError ? (
        <RetryPanel
          title="暂时无法激活"
          message={accountError(entry.error)}
          busy={entry.isFetching}
          onRetry={() => void entry.refetch()}
        />
      ) : (
        <TeacherInvitationForms
          token={token}
          entry={entry.data}
          refreshEntry={() => void entry.refetch()}
        />
      )}
    </AccountCard>
  );
}

function TeacherInvitationForms({
  token,
  entry,
  refreshEntry,
}: {
  token?: string;
  entry: EntryContext;
  refreshEntry: () => void;
}) {
  const [resending, setResending] = useState(false);
  if (!token || resending) {
    return (
      <ResendInvitationForm
        entry={entry}
        back={token ? () => setResending(false) : undefined}
        refreshEntry={refreshEntry}
      />
    );
  }
  return (
    <ActivateInvitationForm
      token={token}
      entry={entry}
      resend={() => setResending(true)}
      refreshEntry={refreshEntry}
    />
  );
}

function ActivateInvitationForm({
  token,
  entry,
  resend,
  refreshEntry,
}: {
  token: string;
  entry: EntryContext;
  resend: () => void;
  refreshEntry: () => void;
}) {
  const navigate = useNavigate();
  const client = useQueryClient();
  const action = useAction();
  const passwordMinLength = asLimit(entry.limits.passwordMinLength);
  const passwordMaxLength = asLimit(entry.limits.passwordMaxLength);
  const displayNameMaxLength = asLimit(entry.limits.displayNameMaxLength);

  function submit(event: FormEvent<HTMLFormElement>) {
    const { values } = submitValues(event);
    void action.run(async () => {
      const name = displayName(value(values, "displayName"), displayNameMaxLength);
      const password = readPassword(values, passwordMinLength, passwordMaxLength);
      try {
        await api.account.activateInvitation(
          { token, inviteRole: "TEACHER", displayName: name, password },
          entry.csrfToken,
        );
      } catch (error) {
        if (error instanceof ApiError && error.code === "EMAIL_VERIFICATION_INVALID") {
          throw new FormProblem("邀请链接无效、已过期或已使用。请重新获取链接。");
        }
        if (error instanceof ApiError && error.code === "CSRF_INVALID") {
          refreshEntry();
          throw new FormProblem("安全校验已失效，请重新提交。");
        }
        throw error;
      }
      client.removeQueries({ queryKey: entryContextQuery.queryKey });
      await navigate({ to: "/login", search: { notice: "activated" }, replace: true });
    });
  }

  return (
    <form className="form" aria-label="激活教师账号" onSubmit={submit}>
      <fieldset disabled={action.busy} className="account-fields">
        <Field label="昵称" name="displayName" autoComplete="nickname" required />
        <RegistrationPasswordFields min={passwordMinLength} max={passwordMaxLength} />
        <button className="button button-block">{action.busy ? "正在激活…" : "激活账号"}</button>
        <button type="button" className="link-button" onClick={resend}>
          重新获取邀请链接
        </button>
      </fieldset>
    </form>
  );
}

function ResendInvitationForm({
  entry,
  back,
  refreshEntry,
}: {
  entry: EntryContext;
  back?: () => void;
  refreshEntry: () => void;
}) {
  const action = useAction();
  const cooldown = useCooldown();

  function requestLink(event: FormEvent<HTMLFormElement>) {
    const { values } = submitValues(event);
    void action.run(
      async () => {
        const email = emailAddress(value(values, "email"));
        const result = await api.account.requestEntryCode(
          { email, purpose: "INVITE_TEACHER" },
          entry.csrfToken,
        );
        cooldown.start(result.resendAfterSeconds);
        return "请求已提交。若该邮箱有有效邀请，请查收新的激活链接。";
      },
      (error) => {
        if (!(error instanceof ApiError)) return;
        if (error.retryAfterSeconds) cooldown.start(error.retryAfterSeconds);
        if (error.code === "CSRF_INVALID") refreshEntry();
      },
    );
  }

  return (
    <form className="form" aria-label="重新获取邀请链接" onSubmit={requestLink}>
      <fieldset disabled={action.busy} className="account-fields">
        <Field label="受邀邮箱" name="email" type="email" autoComplete="email" required />
        <button className="button button-block" disabled={cooldown.seconds > 0}>
          {cooldown.seconds > 0 ? `${cooldown.seconds} 秒后重试` : "发送邀请链接"}
        </button>
        {back ? (
          <button type="button" className="link-button" onClick={back}>
            返回激活
          </button>
        ) : null}
      </fieldset>
    </form>
  );
}
