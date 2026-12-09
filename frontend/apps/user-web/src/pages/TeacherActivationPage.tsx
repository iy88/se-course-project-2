import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useNavigate } from "@tanstack/react-router";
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
} from "@project2/account-ui";
import {
  clearProtectedCaches,
  entryContextQuery,
  identityQueryKey,
  publishIdentityEvent,
  type Identity,
} from "../identity";

type EntryContext = components["schemas"]["EntryContext"];
type InvitationStatus = components["schemas"]["InvitationStatusResponse"];

const invalidLinkMessage = "该邮箱与邀请链接不匹配，或邀请已失效。";

function parseToken(token?: string) {
  return token && /^[A-Za-z0-9_-]{43}$/u.test(token) ? token : undefined;
}

function useActivationToken(incomingToken?: string) {
  const navigate = useNavigate();
  const token = parseToken(incomingToken);

  useEffect(() => {
    if (token) return;
    void navigate({ to: "/login", search: {}, replace: true, resetScroll: false });
  }, [navigate, token]);

  return token;
}

export function TeacherActivationPage({ incomingToken }: { incomingToken?: string }) {
  const token = useActivationToken(incomingToken);
  const entry = useQuery(entryContextQuery);

  if (!token) {
    return (
      <AccountCard returnToLogin={{}}>
        <LoadingScreen label="正在返回登录…" />
      </AccountCard>
    );
  }

  return (
    <AccountCard returnToLogin={{}}>
      {entry.isPending ? (
        <>
          <ActivationHeader title="激活教师账号" lead="正在准备激活…" />
          <LoadingScreen label="正在准备激活…" />
        </>
      ) : entry.isError ? (
        <>
          <ActivationHeader title="暂时无法激活" lead="请稍后重试。" />
          <RetryPanel
            title="暂时无法激活"
            message={accountError(entry.error)}
            busy={entry.isFetching}
            onRetry={() => void entry.refetch()}
          />
        </>
      ) : (
        <TeacherInvitationFlow
          token={token}
          entry={entry.data}
          refreshEntry={() => void entry.refetch()}
        />
      )}
    </AccountCard>
  );
}

function TeacherInvitationFlow({
  token,
  entry,
  refreshEntry,
}: {
  token: string;
  entry: EntryContext;
  refreshEntry: () => void;
}) {
  const status = useQuery({
    queryKey: ["account", "invitation-status", token] as const,
    queryFn: () => {
      if (!token) throw new Error("Invitation token is not ready.");
      return api.account.inspectInvitation({ token }, entry.csrfToken);
    },
    retry: false,
    staleTime: 0,
  });

  if (status.isPending) {
    return (
      <>
        <ActivationHeader title="激活教师账号" lead="正在检查邀请链接…" />
        <LoadingScreen label="正在检查邀请链接…" />
      </>
    );
  }

  if (status.isError) {
    return (
      <>
        <ActivationHeader title="暂时无法检查邀请链接" lead="请稍后重试。" />
        <RetryPanel
          title="暂时无法检查邀请链接"
          message={accountError(status.error)}
          busy={status.isFetching}
          onRetry={() => void status.refetch()}
        />
      </>
    );
  }

  if (status.data.status === "ACTIVE" && status.data.inviteRole === "TEACHER") {
    return (
      <>
        <ActivationHeader title="激活教师账号" lead="设置昵称和密码，即可开通教师账号。" />
        <ActivateInvitationForm
          token={token}
          entry={entry}
          refreshEntry={refreshEntry}
          refreshStatus={() => status.refetch()}
        />
      </>
    );
  }

  if (status.data.status === "EXPIRED" && status.data.inviteRole === "TEACHER") {
    return (
      <>
        <ActivationHeader
          title="重新获取教师邀请链接"
          lead="邀请链接已过期。请输入收到邀请的邮箱，我们会补发新的激活链接。"
        />
        <ResendInvitationForm
          token={token}
          entry={entry}
          refreshEntry={refreshEntry}
          refreshStatus={() => status.refetch()}
        />
      </>
    );
  }

  return (
    <>
      <ActivationHeader title="邀请链接不可用" lead={invalidLinkCopy(status.data)} />
    </>
  );
}

function invalidLinkCopy(status: InvitationStatus) {
  if (status.status === "INVALID") {
    return "该邀请链接无效、已过期或已使用。请返回登录。";
  }
  return "该邀请链接不属于教师账号，不能在这里激活。请返回登录。";
}

function ActivationHeader({ title, lead }: { title: string; lead: string }) {
  return (
    <header className="auth-head">
      <h1>{title}</h1>
      <p className="lead">{lead}</p>
    </header>
  );
}

function ActivateInvitationForm({
  token,
  entry,
  refreshEntry,
  refreshStatus,
}: {
  token: string;
  entry: EntryContext;
  refreshEntry: () => void;
  refreshStatus: () => Promise<unknown>;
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
          // The retained token may have expired or been consumed while the form was open.
          try {
            await refreshStatus();
          } catch {
            // Keep the rejection visible even when the status recheck is temporarily unavailable.
          }
          throw new FormProblem("邀请链接无效、已过期或已使用。请重新获取链接。");
        }
        if (error instanceof ApiError && error.code === "CSRF_INVALID") {
          refreshEntry();
          throw new FormProblem("安全校验已失效，请重新提交。");
        }
        throw error;
      }
      const current = client.getQueryData<Identity | null>(identityQueryKey);
      try {
        await api.account.signOut();
      } catch {
        // Activation is already committed; the local identity is cleared below either way.
      }
      client.setQueryData(identityQueryKey, null);
      clearProtectedCaches(client);
      client.removeQueries({ queryKey: entryContextQuery.queryKey });
      if (current) {
        publishIdentityEvent({ type: "signed-out", issuedAt: current.session.issuedAt });
      }
      await navigate({ to: "/login", search: { notice: "activated" }, replace: true });
    });
  }

  return (
    <form className="form" aria-label="激活教师账号" onSubmit={submit}>
      <fieldset disabled={action.busy} className="account-fields">
        <Field label="昵称" name="displayName" autoComplete="nickname" required />
        <RegistrationPasswordFields min={passwordMinLength} max={passwordMaxLength} />
        <button className="button button-block">{action.busy ? "正在激活…" : "激活账号"}</button>
      </fieldset>
    </form>
  );
}

function ResendInvitationForm({
  entry,
  token,
  refreshEntry,
  refreshStatus,
}: {
  entry: EntryContext;
  token: string;
  refreshEntry: () => void;
  refreshStatus?: () => Promise<unknown>;
}) {
  const action = useAction();
  const cooldown = useCooldown();
  const [problem, setProblem] = useState<string>();

  useEffect(() => {
    setProblem(undefined);
  }, [token]);

  function requestLink(event: FormEvent<HTMLFormElement>) {
    const { values } = submitValues(event);
    setProblem(undefined);
    void action.run(
      async () => {
        const email = emailAddress(value(values, "email"));
        let result: components["schemas"]["InvitationResendResponse"];
        try {
          result = await api.account.resendInvitation({ token, email }, entry.csrfToken);
        } catch (error) {
          if (error instanceof ApiError && error.code === "EMAIL_VERIFICATION_INVALID") {
            setProblem(invalidLinkMessage);
            try {
              await refreshStatus?.();
            } catch {
              // Keep the rejection visible even when the status recheck is temporarily unavailable.
            }
            throw new FormProblem(invalidLinkMessage);
          }
          if (error instanceof ApiError && error.code === "CSRF_INVALID") refreshEntry();
          throw error;
        }
        cooldown.start(result.resendAfterSeconds);
        return "补发申请已提交。请查收新的教师激活邮件。";
      },
      (error) => {
        if (error instanceof ApiError && error.retryAfterSeconds) {
          cooldown.start(error.retryAfterSeconds);
        }
      },
    );
  }

  return (
    <form className="form" aria-label="重新获取教师邀请链接" onSubmit={requestLink}>
      <fieldset disabled={action.busy} className="account-fields">
        <Field
          label="受邀邮箱"
          name="email"
          type="email"
          autoComplete="email"
          required
          aria-invalid={Boolean(problem)}
          aria-describedby={problem ? "activation-resend-problem" : undefined}
          onChange={() => setProblem(undefined)}
        />
        {problem ? (
          <p id="activation-resend-problem" className="notice notice-error" role="alert">
            {problem}
          </p>
        ) : null}
        <button className="button button-block" disabled={cooldown.seconds > 0}>
          {cooldown.seconds > 0 ? `${cooldown.seconds} 秒后重试` : "补发激活邮件"}
        </button>
      </fieldset>
    </form>
  );
}
