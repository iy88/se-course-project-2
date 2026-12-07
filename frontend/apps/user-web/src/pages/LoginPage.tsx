import { Link } from "@tanstack/react-router";
import { useId } from "react";
import { useSignInForm } from "../hooks/use-sign-in-form";
import { entryContextErrorMessage } from "../messages";
import { LoadingScreen, Notice, RetryPanel } from "../components/StatusPanel";

const loginNotices = {
  registered: "注册成功，请登录。",
  reset: "密码已重置，请使用新密码登录。",
  activated: "教师账号已激活，请登录。",
  password: "密码已修改，请重新登录。",
  email: "邮箱已更新，请使用新邮箱登录。",
} as const;

type NoticeCode = keyof typeof loginNotices;
export function loginNoticeOf(value: unknown): NoticeCode | undefined {
  return typeof value === "string" && Object.hasOwn(loginNotices, value)
    ? (value as NoticeCode)
    : undefined;
}

type Props = { redirectTo: string | undefined; notice?: NoticeCode };

export function LoginPage({ redirectTo, notice }: Props) {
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
          <p className="lead">使用你的邮箱和密码登录。</p>
        </header>
        {notice ? <Notice tone="info">{loginNotices[notice]}</Notice> : null}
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
        <div className="account-entry-links">
          <Link to="/register" search={{ redirect: redirectTo }}>
            注册账号
          </Link>
          <Link to="/forgot-password" search={{ redirect: redirectTo }}>
            忘记密码？
          </Link>
          <Link to="/activate-teacher" search={{ redirect: redirectTo }}>
            激活教师账号
          </Link>
        </div>
      </div>
    </section>
  );
}
