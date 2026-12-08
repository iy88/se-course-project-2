import { Link } from "@tanstack/react-router";
import { AccountMenu } from "@project2/account-ui";
import { NavigationDrawer, ProductHeader, SiteNavigation } from "@project2/ui/shell";
import { api } from "../api";
import type { Identity } from "../identity";

function currentPage(pathname: string, target: string) {
  return pathname.startsWith(target) ? "page" : undefined;
}

function AdminNavigation({ pathname }: { pathname: string }) {
  return (
    <SiteNavigation label="管理功能">
      <Link
        to="/accounts"
        search={{ page: 1, size: 20 }}
        className="site-navigation-link"
        aria-current={currentPage(pathname, "/accounts")}
      >
        账号
      </Link>
      <Link
        to="/teacher-applications"
        search={{ page: 1, size: 20, sort: "submittedAt,asc" }}
        className="site-navigation-link"
        aria-current={currentPage(pathname, "/teacher-applications")}
      >
        教师资格
      </Link>
    </SiteNavigation>
  );
}

function AdminMobileNavigation({ pathname }: { pathname: string }) {
  return (
    <NavigationDrawer>
      {(close) => (
        <>
          <Link
            to="/accounts"
            search={{ page: 1, size: 20 }}
            aria-current={currentPage(pathname, "/accounts")}
            onClick={close}
          >
            账号
          </Link>
          <Link
            to="/teacher-applications"
            search={{ page: 1, size: 20, sort: "submittedAt,asc" }}
            aria-current={currentPage(pathname, "/teacher-applications")}
            onClick={close}
          >
            教师资格
          </Link>
        </>
      )}
    </NavigationDrawer>
  );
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
  const brand = (
    <h1 className="site-brand-heading">
      <Link to="/accounts" search={{ page: 1, size: 20 }} className="site-wordmark">
        课笺
      </Link>
      <span className="site-brand-scope">· 管理端</span>
    </h1>
  );

  return (
    <ProductHeader
      brand={brand}
      mobileNavigation={
        administrator && identity ? <AdminMobileNavigation pathname={pathname} /> : null
      }
      navigation={administrator && identity ? <AdminNavigation pathname={pathname} /> : null}
      actions={
        administrator && identity ? (
          <div className="app-identity">
            <AccountMenu
              identity={identity}
              accountApi={api.account}
              accountTag="管理员"
              accountSettings={(close) => (
                <Link
                  to="/account"
                  className="account-link"
                  activeOptions={{ exact: true }}
                  onClick={close}
                >
                  账号设置
                </Link>
              )}
              signingOut={signOut.isPending}
              onSignOut={signOut.start}
            />
          </div>
        ) : null
      }
    />
  );
}
