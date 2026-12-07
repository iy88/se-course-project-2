import { Link } from "@tanstack/react-router";
import { canUse } from "../identity";
import { sessionIdentity, useSessionState } from "../session";

export function HomePage() {
  const current = sessionIdentity(useSessionState());
  const pending = current?.accessLevel === "PENDING_TEACHER";

  return (
    <section className="page home">
      <header className="page-head">
        <h1>教学资料平台</h1>
        <p className="lead">
          {current ? `你好，${current.displayName}。` : "使用已开通的账号登录。"}
        </p>
      </header>
      <div className="home-actions">
        {current === null ? (
          <Link to="/login" search={{}} className="button">
            登录
          </Link>
        ) : pending ? (
          <Link to="/pending" className="button">
            查看审核状态
          </Link>
        ) : (
          <Link to="/account" className="button">
            进入我的空间
          </Link>
        )}
        {current && canUse(current, "teacher") ? (
          <Link to="/teacher" className="link-action">
            教师工作区
          </Link>
        ) : null}
      </div>
    </section>
  );
}
