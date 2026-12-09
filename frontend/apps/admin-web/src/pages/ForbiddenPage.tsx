import { useSignOut } from "../hooks/use-sign-out";

/** Shown to a signed-in account without administrator access; management content stays hidden. */
export function ForbiddenPage() {
  const signOut = useSignOut();

  return (
    <section className="auth-card forbidden-card" role="alert">
      <div className="auth-head">
        <h1>当前账号无法进入管理端</h1>
        <p className="lead">管理端仅对管理员账号开放。</p>
      </div>
      <button
        type="button"
        className="button button-primary"
        disabled={signOut.isPending}
        onClick={signOut.start}
      >
        切换账号
      </button>
    </section>
  );
}
