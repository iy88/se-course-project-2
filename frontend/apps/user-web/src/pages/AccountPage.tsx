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
      <h1>我的空间</h1>
      <p className="lead">这里的身份与状态来自服务器返回的当前登录身份。</p>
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
        <div>
          <dt>本次登录时间</dt>
          <dd>{formatTimestamp(current.session.issuedAt)}</dd>
        </div>
        <div>
          <dt>会话绝对到期</dt>
          <dd>{formatTimestamp(current.session.absoluteExpiresAt)}</dd>
        </div>
      </dl>
      <h2>可用能力</h2>
      <ul className="capability-list">
        <li>学生能力：{canUse(current, "student") ? "可用" : "不可用"}</li>
        <li>教师能力：{canUse(current, "teacher") ? "可用" : "不可用"}</li>
      </ul>
    </section>
  );
}
