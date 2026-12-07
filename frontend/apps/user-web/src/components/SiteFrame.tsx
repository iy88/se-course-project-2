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

export function LoginHeader() {
  return (
    <header className="login-header site-width">
      <Brand />
    </header>
  );
}
