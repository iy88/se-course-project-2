import { useId, useRef, type ReactNode } from "react";

export function NavigationIcon({
  name = "back",
}: {
  name?:
    | "back"
    | "forward"
    | "refresh"
    | "notifications"
    | "tasks"
    | "feedback"
    | "chapter"
    | "material"
    | "course"
    | "cover"
    | "category"
    | "tag";
}) {
  const paths = {
    course: "M2 9l10-5 10 5-10 5z M6 11v6q6 5 12 0v-6 M22 9v7",
    cover: "M3 4h18v16H3z M3 17l5-5 4 4 4-6 5 6 M8 8h.1",
    category: "M3 5h7l2 3h9v11H3z",
    tag: "M3 3h9l9 9-9 9-9-9z M8 8h.1",
    back: "M19 12H5m7-7-7 7 7 7",
    forward: "M5 12h14m-7-7 7 7-7 7",
    refresh: "M20 11a8.1 8.1 0 0 0-15.5-3M4 4v4h4M4 13a8.1 8.1 0 0 0 15.5 3M20 20v-4h-4",
    notifications: "M18 8a6 6 0 0 0-12 0c0 7-3 9-3 9h18s-3-2-3-9m-8 12a2 2 0 0 0 4 0",
    tasks: "M10 6h10m-10 6h10m-10 6h10M4 6h1m-1 6h1m-1 6h1",
    feedback: "M20 4H4v12h4l4 4 4-4h4z M8 8h8m-8 4h6",
    chapter: "M12 6v14m0-14C9 4 6 4 3 5v13c3-1 6-1 9 2 3-3 6-3 9-2V5c-3-1-6-1-9 1z",
    material: "M7 3h7l5 5v13H5V3h2m7 0v6h5M8 13h8m-8 4h8",
  };
  return (
    <svg
      className="navigation-icon"
      viewBox="0 0 24 24"
      fill="none"
      stroke="currentColor"
      strokeWidth="2"
      strokeLinecap="round"
      strokeLinejoin="round"
      aria-hidden="true"
    >
      <path d={paths[name]} />
    </svg>
  );
}

export function ProductHeader({
  brand,
  navigation,
  actions,
  mobileNavigation,
}: {
  brand: ReactNode;
  navigation?: ReactNode;
  actions?: ReactNode;
  mobileNavigation?: ReactNode;
}) {
  return (
    <header className="app-header">
      <div className="app-header-inner site-width">
        {mobileNavigation}
        <div className="site-brand">{brand}</div>
        {navigation}
        <div className="header-actions">
          <div className="account-bar">{actions}</div>
        </div>
      </div>
    </header>
  );
}

export function SiteNavigation({ label, children }: { label: string; children: ReactNode }) {
  return (
    <nav className="site-navigation" aria-label={label}>
      {children}
    </nav>
  );
}

export function NavigationDrawer({
  children,
  title = "导航",
  triggerLabel = "打开导航",
}: {
  children: (close: () => void) => ReactNode;
  title?: string;
  triggerLabel?: string;
}) {
  const id = useId();
  const titleId = useId();
  const dialog = useRef<HTMLDialogElement>(null);
  const trigger = useRef<HTMLButtonElement>(null);
  const closeButton = useRef<HTMLButtonElement>(null);
  const close = () => dialog.current?.close();

  function open() {
    dialog.current?.showModal();
    closeButton.current?.focus();
  }

  return (
    <div className="mobile-navigation">
      <button
        type="button"
        className="mobile-menu-icon"
        aria-label={triggerLabel}
        aria-haspopup="dialog"
        aria-controls={id}
        ref={trigger}
        onClick={open}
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
        aria-labelledby={titleId}
        onClose={() => trigger.current?.focus({ preventScroll: true })}
      >
        <header className="mobile-menu-heading">
          <h2 id={titleId}>{title}</h2>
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
        <nav aria-label={`${title}菜单`} className="mobile-menu-links">
          {children(close)}
        </nav>
      </dialog>
    </div>
  );
}
