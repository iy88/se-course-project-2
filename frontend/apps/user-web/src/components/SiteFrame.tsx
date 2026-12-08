import type { ReactNode } from "react";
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

export function SiteFooter() {
  return (
    <footer className="site-footer">
      <div className="site-width">© 课笺</div>
    </footer>
  );
}

type AccountCardProps = {
  children: ReactNode;
  returnToLogin?: { redirect?: string };
};

export function AccountCard({ children, returnToLogin }: AccountCardProps) {
  const cardClass = returnToLogin ? "auth-card auth-card-wide" : "auth-card";
  return (
    <section className="auth">
      <div className={cardClass}>
        {returnToLogin ? (
          <div className="auth-card-navigation">
            <Link to="/login" search={returnToLogin} className="auth-back-link">
              <span aria-hidden="true">←</span>
              返回登录
            </Link>
          </div>
        ) : null}
        {children}
      </div>
    </section>
  );
}
