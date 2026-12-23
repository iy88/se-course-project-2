import { courseHref } from "@project2/api-client";
import { useRouter } from "@tanstack/react-router";
import type { ComponentPropsWithoutRef, MouseEvent, ReactNode } from "react";

type Navigation = { navigate: (options: { to: string }) => Promise<unknown> };

type Props = Pick<ComponentPropsWithoutRef<"a">, "aria-label" | "title"> & {
  courseId: string;
  sectionId?: string;
  className?: string;
  ariaCurrent?: "page" | "location";
  onNavigate?: () => void;
  children: ReactNode;
};

/**
 * Client-side link to the reading routes. `router.tsx` mounts them through a conditional spread, so
 * the generated `to` union does not list them even when they are mounted. The href comes from the
 * published `courseHref` helper and navigation uses the same router API as `Link`; modified clicks
 * and middle clicks stay with the browser.
 */
export function ReadingLink({
  courseId,
  sectionId,
  className,
  ariaCurrent,
  onNavigate,
  children,
  ...accessibleLabel
}: Props) {
  const router = useRouter();
  const href = courseHref(courseId, sectionId);

  const handleClick = (event: MouseEvent<HTMLAnchorElement>) => {
    if (
      event.defaultPrevented ||
      event.button !== 0 ||
      event.metaKey ||
      event.ctrlKey ||
      event.shiftKey ||
      event.altKey
    ) {
      return;
    }
    event.preventDefault();
    onNavigate?.();
    void (router as unknown as Navigation).navigate({ to: href });
  };

  return (
    <a
      {...accessibleLabel}
      href={href}
      className={className}
      aria-current={ariaCurrent}
      onClick={handleClick}
    >
      {children}
    </a>
  );
}
