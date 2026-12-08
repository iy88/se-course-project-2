import type { ReactNode } from "react";
import { BackLinkLabel } from "@project2/ui/shell";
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
  returnToLogin?: { redirect?: string };
};

export function AccountCard({ children, returnToLogin }: AccountCardProps) {
  const cardClass = returnToLogin ? "auth-card auth-card-wide" : "auth-card";
  return (
    <section className="auth">
      <div className={cardClass}>
        {returnToLogin ? (
          <div className="auth-card-navigation">
            <Link to="/login" search={returnToLogin} className="back-link">
              <BackLinkLabel />
            </Link>
          </div>
        ) : null}
        {children}
      </div>
    </section>
  );
}
