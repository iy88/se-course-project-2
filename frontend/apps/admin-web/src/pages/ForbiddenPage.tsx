import { Link } from "@tanstack/react-router";
import { useSessionState, sessionIdentity } from "../session";

/**
 * Shown to a signed-in account whose access level is not the administrator level. It names the
 * current level and offers the entries that are actually available to it, and it never renders a
 * management view.
 */
export function ForbiddenPage() {
  const session = useSessionState();
  const identity = sessionIdentity(session);

  return (
    <section className="panel panel-narrow" role="alert">
      <h2>当前身份没有管理端权限</h2>
      {identity ? (
        <p className="panel-hint">
          已登录：{identity.displayName}（{identity.email}），权限层级 {identity.accessLevel}。
        </p>
      ) : (
        <p className="panel-hint">请使用管理员账号登录。</p>
      )}
      <p className="panel-hint">管理端的所有入口都要求管理员权限层级，服务端也会独立校验。</p>
      <Link to="/sign-in" search={{}} className="button button-primary">
        使用其他账号登录
      </Link>
    </section>
  );
}
