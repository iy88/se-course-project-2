import { Link } from "@tanstack/react-router";
import { useIdentity } from "../identity";
import { accessLevelLabel } from "../messages";

export function HomePage() {
  const identity = useIdentity();
  const current = identity.data ?? null;

  return (
    <section className="page">
      <h1>教学资料平台</h1>
      <p className="lead">一级入口可以匿名浏览；进入受保护页面或调用业务服务前需要登录。</p>
      {current ? (
        <p className="notice" role="status">
          当前登录：{current.displayName}（{accessLevelLabel(current.accessLevel)}）
        </p>
      ) : null}
      <div className="card-grid">
        {current ? (
          <article className="card">
            <h2>我的空间</h2>
            <p>查看当前身份、访问级别和可用能力。</p>
            <Link
              to={current.accessLevel === "PENDING_TEACHER" ? "/pending" : "/account"}
              className="card-action"
            >
              {current.accessLevel === "PENDING_TEACHER" ? "查看待批状态" : "进入我的空间"}
            </Link>
          </article>
        ) : (
          <article className="card">
            <h2>登录</h2>
            <p>使用已开通的账号登录，登录后可进入受保护页面。</p>
            <Link to="/login" search={{}} className="card-action">
              去登录
            </Link>
          </article>
        )}
        <article className="card">
          <h2>教师工作区</h2>
          <p>需要教师能力；没有该能力时会被带回本端可访问入口。</p>
          <Link to="/teacher" className="card-action">
            打开教师工作区
          </Link>
        </article>
        <article className="card">
          <h2>教师资格待批</h2>
          <p>待批账号只有最低访问入口，不继承学生或教师能力。</p>
          <Link to="/pending" className="card-action">
            查看待批入口
          </Link>
        </article>
      </div>
    </section>
  );
}
