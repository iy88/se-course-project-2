import { toast } from "@project2/ui/notifications";
import { NavigationIcon } from "@project2/ui/shell";
import { useQuery, useQueryClient, type QueryClient } from "@tanstack/react-query";
import { Link, useNavigate } from "@tanstack/react-router";
import { ApiError, type components } from "@project2/api-client";
import { useEffect, useState, type FormEvent } from "react";
import { api } from "../api";
import { LoadingScreen, Notice } from "../components/StatusPanel";
import { InviteLinkForm } from "../components/InviteLinkForm";
import {
  clearProtectedCaches,
  entryContextQuery,
  identityQueryKey,
  publishIdentityEvent,
  type Identity,
} from "../identity";
import { limitOf } from "../limits";
import { apiErrorMessage } from "../messages";

type EntryContext = components["schemas"]["EntryContext"];

function validToken(token?: string) {
  return token && /^[A-Za-z0-9_-]{43}$/u.test(token) ? token : undefined;
}

function useActivationToken(incomingToken?: string) {
  const navigate = useNavigate();
  const token = validToken(incomingToken);

  useEffect(() => {
    if (token) return;
    void navigate({ to: "/sign-in", search: {}, replace: true, resetScroll: false });
  }, [navigate, token]);

  return token;
}

function FieldError({ id, message }: { id: string; message: string }) {
  return (
    <p id={id} className="notice notice-error" role="alert">
      {message}
    </p>
  );
}

function ActivationHeader({ title, lead }: { title: string; lead: string }) {
  return (
    <>
      <h2>{title}</h2>
      <p className="panel-hint">{lead}</p>
    </>
  );
}

type Navigate = ReturnType<typeof useNavigate>;

async function activateAdminAccount({
  token,
  entry,
  current,
  displayName,
  password,
  client,
  navigate,
}: {
  token: string;
  entry: EntryContext;
  current: Identity | null | undefined;
  displayName: string;
  password: string;
  client: QueryClient;
  navigate: Navigate;
}) {
  await api.account.activateInvitation(
    { token, inviteRole: "ADMIN", displayName, password },
    entry.csrfToken,
  );
  try {
    await api.account.signOut();
  } catch (failure) {
    if (!(failure instanceof ApiError && failure.status === 401)) {
      toast.error(apiErrorMessage(failure, "账号已激活，但当前登录状态未能清除。"));
    }
  }
  client.setQueryData(identityQueryKey, null);
  clearProtectedCaches(client);
  await client.invalidateQueries({ queryKey: entryContextQuery.queryKey, refetchType: "none" });
  if (current) {
    publishIdentityEvent({ type: "signed-out", issuedAt: current.session.issuedAt });
  }
  toast.success("管理员账号已激活，请登录。");
  await navigate({ to: "/sign-in", search: {}, replace: true });
}

async function submitActivation(
  event: FormEvent<HTMLFormElement>,
  {
    token,
    entry,
    client,
    navigate,
    refreshEntry,
    refreshStatus,
    pending,
    setBlankName,
    setMismatch,
    setPending,
  }: {
    token: string;
    entry: EntryContext;
    client: QueryClient;
    navigate: Navigate;
    refreshEntry: () => void;
    refreshStatus: () => Promise<unknown>;
    pending: boolean;
    setBlankName: (value: boolean) => void;
    setMismatch: (value: boolean) => void;
    setPending: (value: boolean) => void;
  },
) {
  event.preventDefault();
  const values = new FormData(event.currentTarget);
  const displayName = String(values.get("displayName") ?? "").trim();
  const password = String(values.get("password") ?? "");
  const passwordsDiffer = password !== values.get("confirmPassword");
  setBlankName(!displayName);
  setMismatch(passwordsDiffer);
  if (pending || !displayName || passwordsDiffer) return;
  setPending(true);
  try {
    const current = client.getQueryData<Identity | null>(identityQueryKey);
    await activateAdminAccount({
      token,
      entry,
      current,
      displayName,
      password,
      client,
      navigate,
    });
  } catch (failure) {
    if (failure instanceof ApiError && failure.code === "EMAIL_VERIFICATION_INVALID") {
      try {
        await refreshStatus();
      } catch {
        // Keep the rejection visible even when the status recheck is temporarily unavailable.
      }
    }
    if (failure instanceof ApiError && failure.code === "CSRF_INVALID") refreshEntry();
    toast.error(apiErrorMessage(failure));
  } finally {
    setPending(false);
  }
}

function ActivationForm({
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
  const [pending, setPending] = useState(false);
  const [mismatch, setMismatch] = useState(false);
  const [blankName, setBlankName] = useState(false);
  const min = limitOf(entry.limits, "passwordMinLength", 12);
  const max = limitOf(entry.limits, "passwordMaxLength", 256);
  const nameMax = limitOf(entry.limits, "displayNameMaxLength", 64);

  return (
    <form
      className="form"
      aria-label="激活管理员账号"
      onSubmit={(event) =>
        void submitActivation(event, {
          token,
          entry,
          client,
          navigate,
          refreshEntry,
          refreshStatus,
          pending,
          setBlankName,
          setMismatch,
          setPending,
        })
      }
    >
      <label className="field">
        <span>昵称</span>
        <input
          name="displayName"
          autoComplete="nickname"
          required
          maxLength={nameMax}
          aria-describedby={blankName ? "activation-name-required" : undefined}
          aria-invalid={blankName}
          onChange={() => setBlankName(false)}
        />
      </label>
      {blankName ? <FieldError id="activation-name-required" message="请填写昵称。" /> : null}
      <label className="field">
        <span>密码</span>
        <input
          name="password"
          type="password"
          autoComplete="new-password"
          required
          minLength={min}
          maxLength={max}
          onChange={() => setMismatch(false)}
        />
      </label>
      <label className="field">
        <span>确认密码</span>
        <input
          name="confirmPassword"
          type="password"
          autoComplete="new-password"
          required
          minLength={min}
          maxLength={max}
          aria-describedby={mismatch ? "activation-password-mismatch" : undefined}
          aria-invalid={mismatch}
          onChange={() => setMismatch(false)}
        />
      </label>
      {mismatch ? (
        <FieldError id="activation-password-mismatch" message="两次输入的密码不一致。" />
      ) : null}
      <button className="button button-primary" type="submit" disabled={pending}>
        {pending ? "正在激活…" : "激活账号"}
      </button>
    </form>
  );
}

function AdminInvitationFlow({
  token,
  entry,
  refreshEntry,
}: {
  token: string;
  entry: EntryContext;
  refreshEntry: () => void;
}) {
  const [nextRequestAt, setNextRequestAt] = useState(0);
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
        <ActivationHeader title="激活管理员账号" lead="正在检查邀请链接…" />
        <LoadingScreen label="正在检查邀请链接…" />
      </>
    );
  }

  if (status.isError) {
    return (
      <>
        <ActivationHeader title="暂时无法检查邀请链接" lead="请稍后重试。" />
        <div className="notice notice-error" role="alert">
          {apiErrorMessage(status.error, "暂时无法检查邀请链接，请重试。")}
          <button type="button" className="link-button" onClick={() => void status.refetch()}>
            重试
          </button>
        </div>
      </>
    );
  }

  if (status.data.status === "ACTIVE" && status.data.inviteRole === "ADMIN") {
    return (
      <>
        <ActivationHeader title="激活管理员账号" lead="设置昵称和密码，即可开通管理员账号。" />
        <ActivationForm
          token={token}
          entry={entry}
          refreshEntry={refreshEntry}
          refreshStatus={() => status.refetch()}
        />
      </>
    );
  }

  if (status.data.status === "EXPIRED" && status.data.inviteRole === "ADMIN") {
    return (
      <>
        <ActivationHeader
          title="重新获取管理员邀请链接"
          lead="邀请链接已过期。请输入收到邀请的邮箱，我们会补发新的激活链接。"
        />
        <InviteLinkForm
          token={token}
          entryCsrfToken={entry.csrfToken}
          refreshEntry={refreshEntry}
          refreshStatus={() => status.refetch()}
          nextRequestAt={nextRequestAt}
          setNextRequestAt={setNextRequestAt}
        />
      </>
    );
  }

  return (
    <>
      <ActivationHeader
        title="邀请链接不可用"
        lead={
          status.data.status === "INVALID"
            ? "该邀请链接无效、已过期或已使用。请返回登录。"
            : "该邀请链接不属于管理员账号，不能在这里激活。请返回登录。"
        }
      />
      <Notice tone="error">请使用管理员邀请邮件中的链接。</Notice>
    </>
  );
}

export function AdminActivationPage({ incomingToken }: { incomingToken?: string }) {
  const token = useActivationToken(incomingToken);
  const entry = useQuery(entryContextQuery);
  const refreshEntry = () => void entry.refetch();

  if (!token) {
    return (
      <section className="panel panel-narrow">
        <LoadingScreen label="正在返回登录…" />
      </section>
    );
  }

  return (
    <section className="panel panel-narrow">
      {entry.isPending ? (
        <>
          <ActivationHeader title="激活管理员账号" lead="正在准备激活…" />
          <LoadingScreen label="正在准备激活…" />
        </>
      ) : entry.isError ? (
        <>
          <ActivationHeader title="暂时无法激活" lead="请稍后重试。" />
          <div className="notice notice-error" role="alert">
            {apiErrorMessage(entry.error, "暂时无法完成激活，请重试。")}
            <button type="button" className="link-button" onClick={refreshEntry}>
              重试
            </button>
          </div>
        </>
      ) : (
        <AdminInvitationFlow token={token} entry={entry.data} refreshEntry={refreshEntry} />
      )}
      <div className="actions">
        <Link
          to="/sign-in"
          search={{}}
          className="navigation-icon-link back-link"
          aria-label="返回登录"
          title="返回登录"
        >
          <NavigationIcon name="back" />
        </Link>
      </div>
    </section>
  );
}
