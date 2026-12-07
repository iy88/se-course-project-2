import { useId } from "react";
import { useSignInForm } from "../hooks/use-sign-in-form";
import { entryContextErrorMessage } from "../messages";
import { LoadingScreen, Notice, RetryPanel } from "../components/StatusPanel";

type Props = { redirectTo: string | undefined };

export function LoginPage({ redirectTo }: Props) {
  const form = useSignInForm(redirectTo);
  const emailId = useId();
  const passwordId = useId();

  if (form.entryContext.isPending) {
    return <LoadingScreen label="正在准备登录信息…" />;
  }

  if (form.entryContext.isError) {
    return (
      <RetryPanel
        title="无法开始登录"
        message={entryContextErrorMessage(form.entryContext.error)}
        actionLabel="重新获取登录信息"
        busy={form.entryContext.isFetching}
        onRetry={form.refreshEntryContext}
      />
    );
  }

  return (
    <section className="auth">
      <div className="auth-card">
        <header className="auth-head">
          <h1>登录</h1>
          <p className="lead">使用已开通的账号登录。</p>
        </header>
        <form className="form" onSubmit={form.submit} noValidate>
          <div className="field">
            <label htmlFor={emailId}>邮箱</label>
            <input
              id={emailId}
              type="email"
              name="email"
              autoComplete="username"
              placeholder="请输入邮箱"
              value={form.email}
              onChange={(event) => form.setEmail(event.target.value)}
              disabled={form.signingIn}
            />
          </div>
          <div className="field">
            <label htmlFor={passwordId}>密码</label>
            <input
              id={passwordId}
              type="password"
              name="password"
              autoComplete="current-password"
              placeholder="请输入密码"
              value={form.password}
              onChange={(event) => form.setPassword(event.target.value)}
              disabled={form.signingIn}
            />
          </div>
          {form.formError ? <Notice tone="error">{form.formError}</Notice> : null}
          {form.signInError ? <Notice tone="error">{form.signInError}</Notice> : null}
          <div className="auth-actions">
            <button type="submit" className="button button-block" disabled={form.signingIn}>
              {form.signingIn ? "正在登录…" : "登录"}
            </button>
            {form.entryExpired ? (
              <button type="button" className="link-button" onClick={form.refreshEntryContext}>
                重新获取登录信息
              </button>
            ) : null}
          </div>
        </form>
      </div>
    </section>
  );
}
