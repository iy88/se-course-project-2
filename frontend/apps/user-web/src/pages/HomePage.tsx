import { Link } from "@tanstack/react-router";
import { useIdentity } from "../identity";
import { accessLevelLabel } from "../messages";

const loginIcon = (
  <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" aria-hidden="true">
    <path d="M15 4h3.5A1.5 1.5 0 0 1 20 5.5v13a1.5 1.5 0 0 1-1.5 1.5H15" />
    <path d="M10 8.5 14 12l-4 3.5" />
    <path d="M14 12H4" />
  </svg>
);

const teacherIcon = (
  <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" aria-hidden="true">
    <path d="M4 5.5A1.5 1.5 0 0 1 5.5 4h13A1.5 1.5 0 0 1 20 5.5v13a1.5 1.5 0 0 1-1.5 1.5h-13A1.5 1.5 0 0 1 4 18.5v-13Z" />
    <path d="M8 9.5h8" />
    <path d="M8 13h5" />
    <path d="M8 16.5h3" />
  </svg>
);

const pendingIcon = (
  <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" aria-hidden="true">
    <circle cx="12" cy="12" r="8" />
    <path d="M12 8v4.3l2.8 1.7" />
  </svg>
);

export function HomePage() {
  const identity = useIdentity();
  const current = identity.data ?? null;
  const pending = current?.accessLevel === "PENDING_TEACHER";

  return (
    <section className="page">
      <div className="hero">
        <p className="eyebrow">已开通账号可直接登录</p>
        <h1>教学资料平台</h1>
        <p className="lead">
          一级入口可以匿名浏览；进入受保护页面或调用业务服务前需要登录，登录后按服务器返回的访问级别进入对应入口。
        </p>
        <div className="hero-actions">
          {current === null ? (
            <Link to="/login" search={{}} className="button">
              登录
            </Link>
          ) : pending ? (
            <Link to="/pending" className="button">
              查看待批状态
            </Link>
          ) : (
            <Link to="/account" className="button">
              进入我的空间
            </Link>
          )}
        </div>
        {current ? (
          <p className="notice" role="status">
            当前登录：{current.displayName}（{accessLevelLabel(current.accessLevel)}）
          </p>
        ) : null}
      </div>

      <div className="card-grid">
        <article className="card">
          <span className="card-icon">{loginIcon}</span>
          <h2>{current ? "我的空间" : "登录"}</h2>
          <p>
            {current
              ? "查看当前身份、访问级别、可用能力与会话时间。"
              : "使用已开通的账号登录，登录后可进入受保护页面。"}
          </p>
          <div className="card-action">
            {current === null ? (
              <Link to="/login" search={{}}>
                去登录
              </Link>
            ) : pending ? (
              <Link to="/pending">查看待批状态</Link>
            ) : (
              <Link to="/account">进入我的空间</Link>
            )}
          </div>
        </article>
        <article className="card">
          <span className="card-icon">{teacherIcon}</span>
          <h2>教师工作区</h2>
          <p>需要教师能力；没有该能力时会被带回本端可访问入口。</p>
          <div className="card-action">
            <Link to="/teacher">打开教师工作区</Link>
          </div>
        </article>
        <article className="card">
          <span className="card-icon">{pendingIcon}</span>
          <h2>教师资格待批</h2>
          <p>待批账号只有最低访问入口，不继承学生或教师能力。</p>
          <div className="card-action">
            <Link to="/pending">查看待批入口</Link>
          </div>
        </article>
      </div>
    </section>
  );
}
