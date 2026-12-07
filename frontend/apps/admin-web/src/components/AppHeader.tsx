import { Link } from "@tanstack/react-router";
import type { Identity } from "../identity";

const links = [
  { to: "/accounts" as const, label: "账号" },
  { to: "/teacher-applications" as const, label: "教师资格" },
  { to: "/invite-teacher" as const, label: "邀请教师" },
];

/**
 * The management entry is only navigable for an administrator, so the navigation is rendered from
 * the checked identity and never from a cached role value.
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
      <h1>教学资料平台管理端</h1>
      {administrator && identity ? (
        <>
          <nav className="app-nav" aria-label="管理功能">
            {links.map((link) => (
              <Link
                key={link.to}
                to={link.to}
                className={pathname.startsWith(link.to) ? "app-nav-link is-active" : "app-nav-link"}
              >
                {link.label}
              </Link>
            ))}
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
