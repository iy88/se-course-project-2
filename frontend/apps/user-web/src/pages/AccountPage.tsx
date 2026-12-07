import { canUse, useIdentity } from "../identity";
import {
  accessLevelLabel,
  accountStatusLabel,
  formatTimestamp,
  qualificationLabel,
  roleLabel,
} from "../messages";

export function AccountPage() {
  const identity = useIdentity();
  const current = identity.data ?? null;
  if (!current) {
    // The route guard clears guarded content while the identity is unknown or gone.
    return null;
  }

  return (
    <section className="page">
      <header className="page-head">
        <p className="eyebrow">当前身份</p>
        <h1>我的空间</h1>
        <p className="lead">这里的身份、访问级别和会话时间都来自服务器返回的当前登录身份。</p>
      </header>
      <div className="detail-grid">
        <section className="card detail-card">
          <h2>账号信息</h2>
          <dl className="detail-list">
            <div>
              <dt>昵称</dt>
              <dd>{current.displayName}</dd>
            </div>
            <div>
              <dt>邮箱</dt>
              <dd>{current.email}</dd>
            </div>
            <div>
              <dt>基础角色</dt>
              <dd>{roleLabel(current.role)}</dd>
            </div>
            <div>
              <dt>访问级别</dt>
              <dd>{accessLevelLabel(current.accessLevel)}</dd>
            </div>
            <div>
              <dt>教师资格</dt>
              <dd>{qualificationLabel(current.teacherQualificationStatus)}</dd>
            </div>
            <div>
              <dt>账号状态</dt>
              <dd>{accountStatusLabel(current.accountStatus)}</dd>
            </div>
          </dl>
        </section>
        <div className="detail-stack">
          <section className="card detail-card">
            <h2>可用能力</h2>
            <ul className="capability-list">
              <li>
                <span>学生能力：</span>
                {canUse(current, "student") ? (
                  <span className="chip chip-ok">可用</span>
                ) : (
                  <span className="chip chip-off">不可用</span>
                )}
              </li>
              <li>
                <span>教师能力：</span>
                {canUse(current, "teacher") ? (
                  <span className="chip chip-ok">可用</span>
                ) : (
                  <span className="chip chip-off">不可用</span>
                )}
              </li>
            </ul>
          </section>
          <section className="card detail-card">
            <h2>本次会话</h2>
            <dl className="detail-list">
              <div>
                <dt>登录时间</dt>
                <dd>{formatTimestamp(current.session.issuedAt)}</dd>
              </div>
              <div>
                <dt>绝对到期</dt>
                <dd>{formatTimestamp(current.session.absoluteExpiresAt)}</dd>
              </div>
              <div>
                <dt>空闲到期</dt>
                <dd>{formatTimestamp(current.session.idleExpiresAt)}</dd>
              </div>
            </dl>
          </section>
        </div>
      </div>
    </section>
  );
}
