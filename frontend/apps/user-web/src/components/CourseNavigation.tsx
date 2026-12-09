import { Link } from "@tanstack/react-router";
import { SiteNavigation } from "@project2/ui/shell";
import { useId, useRef } from "react";
import { courseCategories } from "../course-categories";

export function CourseNavigation({ teacher }: { teacher: boolean }) {
  const id = useId();
  const panel = useRef<HTMLDivElement>(null);
  const close = () => panel.current?.hidePopover();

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
      <Link
        to="/questions"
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
