import { materialSettings } from "../../../../material-settings";
import { Link } from "@tanstack/react-router";
import { AccountMenu } from "@project2/account-ui";
import { NavigationDrawer, ProductHeader, SiteNavigation } from "@project2/ui/shell";
import { api } from "../api";
import type { Identity } from "../identity";
import { NotificationEntry } from "./NotificationEntry";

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
      <Link
        to="/courses"
        search={{}}
        className="site-navigation-link"
        aria-current={currentPage(pathname, "/courses")}
      >
        课程管理
      </Link>
      <Link
        to="/maintenance"
        className="site-navigation-link"
        aria-current={currentPage(pathname, "/maintenance")}
      >
        维护待办
      </Link>
      <Link
        to="/materials"
        search={{ page: 1, size: materialSettings.pageSize }}
        className="site-navigation-link"
        aria-current={currentPage(pathname, "/materials")}
      >
        资料
      </Link>
      <Link
        to="/feedback"
        className="site-navigation-link"
        aria-current={currentPage(pathname, "/feedback")}
      >
        反馈处理
      </Link>
      <Link
        to="/statistics"
        className="site-navigation-link"
        aria-current={currentPage(pathname, "/statistics")}
      >
        统计
      </Link>
    </SiteNavigation>
  );
}

function AdminMobileNavigation({
  pathname,
  administrator,
}: {
  pathname: string;
  administrator: boolean;
}) {
  return (
    <NavigationDrawer>
      {(close) =>
        administrator ? (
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
            <Link
              to="/courses"
              search={{}}
              aria-current={currentPage(pathname, "/courses")}
              onClick={close}
            >
              课程管理
            </Link>
            <Link
              to="/maintenance"
              aria-current={currentPage(pathname, "/maintenance")}
              onClick={close}
            >
              维护待办
            </Link>
            <Link
              to="/materials"
              search={{ page: 1, size: materialSettings.pageSize }}
              aria-current={currentPage(pathname, "/materials")}
              onClick={close}
            >
              资料
            </Link>
            <Link to="/feedback" aria-current={currentPage(pathname, "/feedback")} onClick={close}>
              反馈处理
            </Link>
            <Link
              to="/statistics"
              aria-current={currentPage(pathname, "/statistics")}
              onClick={close}
            >
              统计
            </Link>
          </>
        ) : (
          <Link to="/sign-in" search={{}} onClick={close}>
            登录
          </Link>
        )
      }
    </NavigationDrawer>
  );
}

/**
 * Management destinations use the verified administrator identity. Public navigation offers sign-in.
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
    </h1>
  );

  return (
    <ProductHeader
      brand={brand}
      mobileNavigation={<AdminMobileNavigation administrator={administrator} pathname={pathname} />}
      navigation={administrator && identity ? <AdminNavigation pathname={pathname} /> : null}
      actions={
        administrator && identity ? (
          <div className="app-identity">
            <NotificationEntry identity={identity} />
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
        ) : (
          <Link to="/sign-in" search={{}} className="header-link">
            登录
          </Link>
        )
      }
    />
  );
}
