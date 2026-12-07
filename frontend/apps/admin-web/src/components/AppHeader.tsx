import { Link } from "@tanstack/react-router";
import type { Identity } from "../identity";

function linkClass(pathname: string, target: string): string {
  return pathname.startsWith(target) ? "app-nav-link is-active" : "app-nav-link";
}

/**
 * The management entry is only navigable for an administrator, so the navigation is rendered from
 * the checked identity and never from a cached role value. The brand reads "课笺 · 管理端" so both
 * ends of the product share one identity.
 */
export function AppHeader({
  identity,
  administrator,
  pathname,
  signOut,
}: {
  identity: Identity | null;
  administrator: boolean;
  pathname: string;
  signOut: { isPending: boolean; start: () => void };
}) {
  return (
    <header className="app-header">
      <h1 className="app-brand">
        <span>课笺</span>
        <span className="app-brand-scope">· 管理端</span>
      </h1>
      {administrator && identity ? (
        <>
          <nav className="app-nav" aria-label="管理功能">
            <Link
              to="/accounts"
              search={{ page: 1, size: 20, sort: "createdAt,desc" }}
              className={linkClass(pathname, "/accounts")}
            >
              账号
            </Link>
            <Link
              to="/teacher-applications"
              search={{ page: 1, size: 20, sort: "submittedAt,asc" }}
              className={linkClass(pathname, "/teacher-applications")}
            >
              教师资格
            </Link>
          </nav>
          <div className="app-identity">
            <span className="app-identity-name">{identity.displayName}</span>
            <button
              type="button"
              className="button"
              disabled={signOut.isPending}
              onClick={signOut.start}
            >
              退出
            </button>
          </div>
        </>
      ) : null}
    </header>
  );
}
