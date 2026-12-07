import { Link } from "@tanstack/react-router";
import { useId, useRef } from "react";
import { courseCategories } from "../course-categories";

export function MobileNavigation({ teacher }: { teacher: boolean }) {
  const id = useId();
  const title = useId();
  const dialog = useRef<HTMLDialogElement>(null);
  const trigger = useRef<HTMLButtonElement>(null);
  const closeButton = useRef<HTMLButtonElement>(null);
  function openMenu() {
    dialog.current?.showModal();
    closeButton.current?.focus();
  }
  const close = () => dialog.current?.close();

  return (
    <div className="mobile-navigation">
      <button
        type="button"
        className="mobile-menu-icon"
        aria-label="打开导航"
        aria-haspopup="dialog"
        aria-controls={id}
        ref={trigger}
        onClick={openMenu}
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
        id={id}
        ref={dialog}
        className="mobile-menu"
        aria-labelledby={title}
        onClose={() => trigger.current?.focus({ preventScroll: true })}
      >
        <header className="mobile-menu-heading">
          <h2 id={title}>导航</h2>
          <button
            className="mobile-menu-icon"
            type="button"
            aria-label="关闭导航"
            ref={closeButton}
            onClick={close}
          >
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
        </header>
        <nav aria-label="移动导航" className="mobile-menu-links">
          <details>
            <summary>探索课程</summary>
            <ul>
              {courseCategories.map(({ id, title }) => (
                <li key={id}>
                  <Link to="/courses" search={{ category: id }} onClick={close}>
                    {title}
                  </Link>
                </li>
              ))}
              <li>
                <Link to="/courses" search={{}} onClick={close}>
                  浏览全部课程
                </Link>
              </li>
            </ul>
          </details>
          <Link to="/questions" onClick={close}>
            问答
          </Link>
          {teacher ? (
            <Link to="/teacher" onClick={close}>
              教师工作区
            </Link>
          ) : null}
        </nav>
      </dialog>
    </div>
  );
}
