import { Link, useNavigate, useRouterState } from "@tanstack/react-router";
import { useId, useRef, useState } from "react";
import { courseCategories } from "../course-categories";

export function CourseNavigation({ teacher }: { teacher: boolean }) {
  const id = useId();
  const panel = useRef<HTMLDivElement>(null);
  const close = () => panel.current?.hidePopover();

  return (
    <nav aria-label="主导航" className="course-navigation">
      <button
        type="button"
        className="explore-trigger"
        popoverTarget={id}
        onClick={(event) => {
          const header = event.currentTarget.closest("header");
          if (header)
            panel.current?.style.setProperty(
              "--explore-top",
              `${header.getBoundingClientRect().bottom}px`,
            );
        }}
      >
        探索
        <svg
          viewBox="0 0 24 24"
          width="20"
          height="20"
          fill="none"
          stroke="currentColor"
          strokeWidth="2"
          strokeLinecap="round"
          strokeLinejoin="round"
          aria-hidden="true"
        >
          <path d="m6 9 6 6 6-6" />
        </svg>
      </button>
      <div id={id} popover="auto" className="explore-panel" ref={panel}>
        <h2>课程分类</h2>
        <ul>
          {courseCategories.map(({ id, title }) => (
            <li key={id}>
              <Link to="/courses" search={{ category: id }} onClick={close}>
                {title}
              </Link>
            </li>
          ))}
        </ul>
        <Link
          to="/courses"
          search={{}}
          onClick={close}
          className="button button-secondary button-sm"
        >
          浏览全部课程
        </Link>
      </div>
      <Link to="/questions" className="nav-link" activeProps={{ className: "nav-link-active" }}>
        问答
      </Link>
      {teacher ? (
        <Link to="/teacher" className="nav-link" activeProps={{ className: "nav-link-active" }}>
          教师工作区
        </Link>
      ) : null}
    </nav>
  );
}

function SearchIcon() {
  return (
    <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" aria-hidden="true">
      <circle cx="10.5" cy="10.5" r="5.5" />
      <path d="m15 15 4 4" />
    </svg>
  );
}

function SearchForm({
  query,
  onSearch,
  focus,
  onInput,
}: {
  query: string;
  onSearch: (query: string) => void;
  focus?: boolean;
  onInput?: (value: string) => void;
}) {
  return (
    <form
      role="search"
      aria-label="课程搜索"
      className="course-search"
      onSubmit={(event) => {
        event.preventDefault();
        onSearch(String(new FormData(event.currentTarget).get("q") ?? "").trim());
      }}
    >
      <input
        type="search"
        name="q"
        aria-label="搜索课程"
        placeholder="搜索课程"
        defaultValue={query}
        autoFocus={focus}
        onChange={onInput ? (event) => onInput(event.currentTarget.value) : undefined}
      />
      <button type="submit" aria-label="搜索" className="course-search-submit">
        <SearchIcon />
      </button>
    </form>
  );
}

export function CourseSearch() {
  const navigate = useNavigate();
  const location = useRouterState({ select: (state) => state.location });
  const dialog = useRef<HTMLDialogElement>(null);
  const [hasInput, setHasInput] = useState(false);
  const id = useId();
  const query =
    location.pathname === "/courses" && typeof location.search.q === "string"
      ? location.search.q
      : "";

  function search(q: string) {
    dialog.current?.close();
    void navigate({ to: "/courses", search: { q: q || undefined } });
  }

  return (
    <div className="course-search-control">
      <div className="course-search-desktop">
        <SearchForm key={location.href} query={query} onSearch={search} />
      </div>
      <button
        type="button"
        className="course-search-submit course-search-trigger"
        aria-label="打开课程搜索"
        aria-haspopup="dialog"
        aria-controls={id}
        onClick={() => dialog.current?.showModal()}
      >
        <SearchIcon />
      </button>
      <dialog
        id={id}
        ref={dialog}
        className="course-search-dialog"
        aria-label="搜索课程"
        closedby={hasInput ? "none" : "any"}
        onCancel={(event) => {
          if (hasInput) event.preventDefault();
        }}
        onClick={(event) => {
          if (!hasInput && event.target === event.currentTarget) event.currentTarget.close();
        }}
        onClose={(event) => {
          event.currentTarget.querySelector("form")?.reset();
          setHasInput(false);
        }}
      >
        <SearchForm
          key={location.href}
          query=""
          onSearch={search}
          onInput={(value) => setHasInput(value.length > 0)}
          focus
        />
        <button
          type="button"
          className="button button-secondary"
          disabled={hasInput}
          onClick={() => dialog.current?.close()}
        >
          取消
        </button>
      </dialog>
    </div>
  );
}
