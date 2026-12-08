import { Link } from "@tanstack/react-router";
import { NavigationDrawer } from "@project2/ui/shell";
import { courseCategories } from "../course-categories";

export function MobileNavigation({ teacher }: { teacher: boolean }) {
  return (
    <NavigationDrawer>
      {(close) => (
        <>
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
        </>
      )}
    </NavigationDrawer>
  );
}
