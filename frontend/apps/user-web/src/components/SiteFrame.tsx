import type { ReactNode } from "react";
import { NavigationIcon } from "@project2/ui/shell";
import { Link } from "@tanstack/react-router";

export function Brand({ signedIn = false }: { signedIn?: boolean }) {
  return (
    <Link
      to={signedIn ? "/dashboard" : "/"}
      className="site-wordmark"
      aria-label={signedIn ? "课笺学习空间" : "课笺首页"}
    >
      课笺
    </Link>
  );
}

type AccountCardProps = {
  children: ReactNode;
  heading?: { title: string; intro: string };
  returnToLogin?: { redirect?: string };
};

export function AccountCard({ children, heading, returnToLogin }: AccountCardProps) {
  const backLink = returnToLogin ? (
    <Link
      to="/login"
      search={returnToLogin}
      className="navigation-icon-link back-link"
      aria-label="返回登录"
      title="返回登录"
    >
      <NavigationIcon name="back" />
    </Link>
  ) : null;
  return (
    <section className="auth">
      <div className="auth-card">
        {heading ? (
          <header className="auth-head">
            <div className="account-heading-row">
              <h1>{heading.title}</h1>
              {backLink}
            </div>
            <p className="lead">{heading.intro}</p>
          </header>
        ) : backLink ? (
          <div className="auth-card-navigation">{backLink}</div>
        ) : null}
        {children}
      </div>
    </section>
  );
}
