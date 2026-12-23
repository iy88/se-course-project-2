import type { ReactNode } from "react";

type Props = {
  children: ReactNode;
  code?: "403" | "404";
  title?: string;
  description?: string | null;
};

export function NotFoundPage({
  children,
  code = "404",
  title = "页面未找到",
  description = "请检查网址，或返回首页继续浏览。",
}: Props) {
  return (
    <section className="not-found-page" aria-labelledby="not-found-title">
      {children}
      <p className="not-found-code">{code}</p>
      <h1 id="not-found-title">{title}</h1>
      {description && <p className="not-found-description">{description}</p>}
    </section>
  );
}
