import { Link } from "@tanstack/react-router";
import { useRef } from "react";

type NavigationProps = {
  home: "/" | "/dashboard";
  teacher: boolean;
};

function ExploreLinks({ home, teacher, close }: NavigationProps & { close?: () => void }) {
  return (
    <>
      {home === "/" ? (
        <Link to="/" hash="discover" onClick={close}>
          发现课程
        </Link>
      ) : (
        <Link to="/account" onClick={close}>
          账号设置
        </Link>
      )}
      {home === "/" ? (
        <Link to="/" hash="faq" onClick={close}>
          常见问题
        </Link>
      ) : null}
      {teacher ? (
        <Link to="/teacher" onClick={close}>
          教师工作区
        </Link>
      ) : null}
    </>
  );
}

export function DesktopNavigation({ home, teacher }: NavigationProps) {
  const explore = useRef<HTMLDetailsElement>(null);
  const close = () => explore.current?.removeAttribute("open");

  return (
    <nav aria-label="主导航" className="desktop-navigation">
      {home === "/" ? (
        <details
          className="explore-menu"
          ref={explore}
          onBlur={(event) => {
            if (!event.currentTarget.contains(event.relatedTarget)) close();
          }}
          onKeyDown={(event) => {
            if (event.key === "Escape" && explore.current?.open) {
              close();
              explore.current.querySelector("summary")?.focus();
            }
          }}
        >
          <summary>探索</summary>
          <div className="explore-links">
            <ExploreLinks home={home} teacher={false} close={close} />
          </div>
        </details>
      ) : null}
      {home === "/" ? (
        <Link to="/" hash="questions" className="nav-link">
          问答
        </Link>
      ) : null}
      {teacher ? (
        <Link to="/teacher" className="nav-link" activeProps={{ className: "nav-link-active" }}>
          教师工作区
        </Link>
      ) : null}
    </nav>
  );
}

export function MobileNavigation({ home, teacher }: NavigationProps) {
  const dialog = useRef<HTMLDialogElement>(null);
  const trigger = useRef<HTMLButtonElement>(null);
  const close = () => dialog.current?.close();

  return (
    <div className="mobile-navigation">
      <button
        className="navigation-icon"
        type="button"
        aria-label="打开导航"
        aria-haspopup="dialog"
        ref={trigger}
        onClick={() => dialog.current?.showModal()}
      >
        <svg
          viewBox="0 0 24 24"
          fill="none"
          stroke="currentColor"
          strokeWidth="2"
          aria-hidden="true"
        >
          <path d="M3 6h18M3 12h18M3 18h18" />
        </svg>
      </button>
      <dialog
        className="navigation-sheet"
        aria-labelledby="mobile-nav-heading"
        ref={dialog}
        onClose={() => trigger.current?.focus({ preventScroll: true })}
      >
        <div className="navigation-sheet-header">
          <h2 id="mobile-nav-heading">探索</h2>
          <button className="navigation-icon" type="button" aria-label="关闭导航" onClick={close}>
            <svg
              viewBox="0 0 24 24"
              fill="none"
              stroke="currentColor"
              strokeWidth="2"
              aria-hidden="true"
            >
              <path d="m5 5 14 14M19 5 5 19" />
            </svg>
          </button>
        </div>
        <nav aria-label="移动导航" className="navigation-sheet-links">
          <ExploreLinks home={home} teacher={teacher} close={close} />
          {home === "/" ? (
            <Link to="/" hash="questions" onClick={close}>
              课程问答
            </Link>
          ) : null}
        </nav>
      </dialog>
    </div>
  );
}
