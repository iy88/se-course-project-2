import type { ReactNode } from "react";

export function NotFoundPage({ children }: { children: ReactNode }) {
  return (
    <section className="not-found-page" aria-labelledby="not-found-title">
      <p className="not-found-code">404</p>
      <h1 id="not-found-title">页面未找到</h1>
      <p className="not-found-description">请检查网址，或返回首页继续浏览。</p>
      {children}
    </section>
  );
}
