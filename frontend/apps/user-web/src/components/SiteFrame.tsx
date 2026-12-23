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

type AccountHeading = { title: string; intro: string; redirect?: string };

export function AccountBackHeading({ title, intro, redirect }: AccountHeading) {
  return (
    <header className="auth-head">
      <div className="back-heading">
        <Link
          to="/login"
          search={{ redirect }}
          className="back-link"
          aria-label="返回登录"
          title="返回登录"
        >
          <NavigationIcon name="back" />
        </Link>
        <h1>{title}</h1>
      </div>
      <p className="lead">{intro}</p>
    </header>
  );
}

export function AccountCard({
  children,
  heading,
}: {
  children: ReactNode;
  heading?: AccountHeading;
}) {
  return (
    <section className="auth">
      <div className="auth-card">
        {heading ? <AccountBackHeading {...heading} /> : null}
        {children}
      </div>
    </section>
  );
}
