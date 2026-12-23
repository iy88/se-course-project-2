import { Link } from "@tanstack/react-router";
import { NavigationIcon } from "@project2/ui/shell";
import { entryPathOf } from "../identity";
import { useSignOut } from "../hooks/use-sign-out";
import { sessionIdentity, useSessionState } from "../session";

export function ForbiddenPage() {
  const identity = sessionIdentity(useSessionState());
  const signOut = useSignOut();
  const entry = identity ? entryPathOf(identity) : "/";

  return (
    <section className="auth-card forbidden-card" role="alert">
      <div className="auth-head">
        <div className="back-heading">
          <Link to={entry} className="back-link" aria-label="返回" title="返回">
            <NavigationIcon name="back" />
          </Link>
          <h1>当前账号无法访问此页面</h1>
        </div>
        <p className="lead">当前账号没有所需权限。</p>
      </div>
      <div className="actions">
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
