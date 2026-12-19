import { NotFoundPage } from "@project2/ui/not-found-page";
import { Link } from "@tanstack/react-router";
import { NavigationIcon } from "@project2/ui/shell";
import { entryPathOf } from "../identity";
import { useSignOut } from "../hooks/use-sign-out";
import { sessionIdentity, useSessionState } from "../session";

type Props = {
  variant?: "default" | "course";
  loginRedirect?: string;
};

export function ForbiddenPage({ variant = "default", loginRedirect }: Props) {
  const identity = sessionIdentity(useSessionState());
  const signOut = useSignOut();
  const entry = identity ? entryPathOf(identity) : "/";

  if (variant === "course") {
    return (
      <NotFoundPage code="403" title="登录后可查看课程详情" description={null}>
        <div className="forbidden-card actions">
          <Link
            to="/login"
            search={loginRedirect ? { redirect: loginRedirect } : {}}
            className="not-found-link"
          >
            登录
          </Link>
          <Link
            to="/courses"
            search={{}}
            className="navigation-icon-link button button-secondary"
            aria-label="返回课程列表"
            title="返回课程列表"
          >
            <NavigationIcon name="back" />
          </Link>
        </div>
      </NotFoundPage>
    );
  }

  return (
    <section className="auth-card forbidden-card" role="alert">
      <div className="auth-head">
        <h1>当前账号无法访问此页面</h1>
        <p className="lead">当前账号没有所需权限。</p>
      </div>
      <div className="actions">
        <Link
          to={entry}
          className="navigation-icon-link button button-primary"
          aria-label="返回"
          title="返回"
        >
          <NavigationIcon name="back" />
        </Link>
        <button
          type="button"
          className="button button-secondary"
          disabled={signOut.isPending}
          onClick={signOut.start}
        >
          切换账号
        </button>
      </div>
    </section>
  );
}
