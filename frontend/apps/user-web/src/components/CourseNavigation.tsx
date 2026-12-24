import { Link } from "@tanstack/react-router";
import { SiteNavigation } from "@project2/ui/shell";
import { useQuery } from "@tanstack/react-query";
import { useNavigate } from "@tanstack/react-router";
import { api } from "../api";
import { useId, useRef, useState } from "react";

export function CourseNavigation({ teacher, signedIn }: { teacher: boolean; signedIn: boolean }) {
  const id = useId();
  const panel = useRef<HTMLDivElement>(null);
  const close = () => panel.current?.hidePopover();
  const categories = useQuery({
    queryKey: ["course-categories"],
    queryFn: () => api.courses.categories(),
    staleTime: 60_000,
  });

  return (
    <SiteNavigation label="主导航">
      <button
        type="button"
        className="site-navigation-link explore-trigger"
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
          {categories.data?.items.map((category) => (
            <li key={category.categoryId}>
              <Link to="/courses" search={{ category: category.categoryId }} onClick={close}>
                {category.name}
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
      <NavigationSearch close={close} />
      {signedIn ? (
        <Link
          to="/semantic-network"
          search={{}}
          onClick={close}
          className="site-navigation-link"
          activeProps={{ "aria-current": "page" }}
        >
          课程网络
        </Link>
      ) : null}
      <Link
        to={signedIn ? "/qa" : "/questions"}
        className="site-navigation-link"
        activeProps={{ "aria-current": "page" }}
      >
        问答
      </Link>
      {teacher ? (
        <Link
          to="/teacher"
          className="site-navigation-link"
          activeProps={{ "aria-current": "page" }}
        >
          教师工作区
        </Link>
      ) : null}
    </SiteNavigation>
  );
}

function NavigationSearch({ close }: { close: () => void }) {
  const navigate = useNavigate();
  const [term, setTerm] = useState("");
  return (
    <form
      className="site-search-form"
      role="search"
      onSubmit={(event) => {
        event.preventDefault();
        close();
        void navigate({ to: "/courses", search: { keyword: term.trim() || undefined } });
      }}
    >
      <label className="site-search-label" htmlFor="site-course-search">
        搜索课程
      </label>
      <input
        id="site-course-search"
        value={term}
        onChange={(event) => setTerm(event.target.value)}
        placeholder="搜索课程"
        autoComplete="off"
      />
      <button type="submit" className="site-search-button" aria-label="搜索">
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
          <circle cx="11" cy="11" r="7" />
          <path d="m20 20-3.4-3.4" />
        </svg>
      </button>
    </form>
  );
}
