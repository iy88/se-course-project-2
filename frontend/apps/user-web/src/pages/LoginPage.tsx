import { useId } from "react";
import { useSignInForm } from "../hooks/use-sign-in-form";
import { entryContextErrorMessage } from "../messages";
import { LoadingScreen, Notice, RetryPanel } from "../components/StatusPanel";

type Props = { redirectTo: string | undefined };

const mark = (
  <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" aria-hidden="true">
    <path d="M4 5.4A2.4 2.4 0 0 1 6.4 3H20v14.6H6.4A2.4 2.4 0 0 0 4 20V5.4Z" />
    <path d="M20 17.6H6.4" />
    <path d="M8.6 7.6h7.2" />
    <path d="M8.6 10.9h4.6" />
  </svg>
);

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
        <div className="auth-head">
          <span className="auth-mark">{mark}</span>
          <h1>登录</h1>
          <p className="lead">使用已开通的账号登录。停用账号不能登录。</p>
        </div>
        <form className="form" onSubmit={form.submit} noValidate>
          <div className="field">
            <label htmlFor={emailId}>邮箱</label>
            <input
              id={emailId}
              type="email"
              name="email"
              autoComplete="username"
              placeholder="name@example.test"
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
            {form.signInError ? (
              <button type="button" className="link-button" onClick={form.refreshEntryContext}>
                重新获取登录信息
              </button>
            ) : null}
          </div>
        </form>
        <p className="auth-note">本轮不提供注册、找回或修改密码。</p>
      </div>
    </section>
  );
}
