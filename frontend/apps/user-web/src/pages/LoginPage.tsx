import { useId, useState } from "react";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { useRouter } from "@tanstack/react-router";
import { api } from "../api";
import {
  entryContextQuery,
  identityQueryKey,
  publishIdentityEvent,
  resolvePostLoginPath,
  type Identity,
} from "../identity";
import { entryContextErrorMessage, signInErrorMessage } from "../messages";
import { LoadingScreen, Notice, RetryPanel } from "../components/StatusPanel";

type Props = { redirectTo: string | undefined };

export function LoginPage({ redirectTo }: Props) {
  const router = useRouter();
  const queryClient = useQueryClient();
  const emailId = useId();
  const passwordId = useId();
  const [email, setEmail] = useState("");
  const [password, setPassword] = useState("");
  const [formError, setFormError] = useState<string | undefined>(undefined);
  const [signInError, setSignInError] = useState<string | undefined>(undefined);

  const entryContext = useQuery(entryContextQuery);
  const limits = entryContext.data?.limits ?? {};
  const passwordMinLength =
    typeof limits.passwordMinLength === "number" ? limits.passwordMinLength : undefined;

  const signIn = useMutation({
    mutationFn: async () => {
      if (!entryContext.data) {
        throw new Error("Entry context is not available.");
      }
      return api.account.signIn({ email, password }, entryContext.data.csrfToken);
    },
    onSuccess: (identity: Identity) => {
      queryClient.setQueryData(identityQueryKey, identity);
      publishIdentityEvent({ type: "signed-in", issuedAt: identity.session.issuedAt });
      setSignInError(undefined);
      void router.navigate({ to: resolvePostLoginPath(identity, redirectTo) });
    },
    onError: (error) => {
      setSignInError(signInErrorMessage(error));
    },
  });

  function validate(): string | undefined {
    if (email.trim().length === 0) return "请输入邮箱。";
    if (!email.includes("@")) return "邮箱格式不正确。";
    if (password.length === 0) return "请输入密码。";
    if (passwordMinLength !== undefined && password.length < passwordMinLength) {
      return `密码至少 ${passwordMinLength} 个字符。`;
    }
    return undefined;
  }

  function onSubmit(event: React.FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const message = validate();
    setFormError(message);
    setSignInError(undefined);
    if (message) return;
    signIn.mutate();
  }

  if (entryContext.isPending) {
    return <LoadingScreen label="正在准备登录信息…" />;
  }

  if (entryContext.isError) {
    return (
      <RetryPanel
        title="无法开始登录"
        message={entryContextErrorMessage(entryContext.error)}
        actionLabel="重新获取登录信息"
        busy={entryContext.isFetching}
        onRetry={() => void entryContext.refetch()}
      />
    );
  }

  return (
    <section className="page page-narrow">
      <h1>登录</h1>
      <p className="lead">使用已开通的账号登录。停用账号不能登录。</p>
      <form className="form" onSubmit={onSubmit} noValidate>
        <label htmlFor={emailId}>邮箱</label>
        <input
          id={emailId}
          type="email"
          name="email"
          autoComplete="username"
          value={email}
          onChange={(event) => setEmail(event.target.value)}
          disabled={signIn.isPending}
        />
        <label htmlFor={passwordId}>密码</label>
        <input
          id={passwordId}
          type="password"
          name="password"
          autoComplete="current-password"
          value={password}
          onChange={(event) => setPassword(event.target.value)}
          disabled={signIn.isPending}
        />
        {formError ? <Notice tone="error">{formError}</Notice> : null}
        {signInError ? (
          <>
            <Notice tone="error">{signInError}</Notice>
            <button
              type="button"
              className="link-button"
              onClick={() => {
                void queryClient.removeQueries({ queryKey: entryContextQuery.queryKey });
                void entryContext.refetch();
                setSignInError(undefined);
              }}
            >
              重新获取登录信息
            </button>
          </>
        ) : null}
        <button type="submit" disabled={signIn.isPending}>
          {signIn.isPending ? "正在登录…" : "登录"}
        </button>
      </form>
    </section>
  );
}
