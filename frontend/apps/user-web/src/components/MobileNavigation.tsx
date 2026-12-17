import { Link } from "@tanstack/react-router";
import { NavigationDrawer } from "@project2/ui/shell";
import { useQuery } from "@tanstack/react-query";
import { api } from "../api";

export function MobileNavigation({ teacher, signedIn }: { teacher: boolean; signedIn: boolean }) {
  const categories = useQuery({
    queryKey: ["course-categories"],
    queryFn: () => api.courses.categories(),
    staleTime: 60_000,
  });
  return (
    <NavigationDrawer>
      {(close) => (
        <>
          <details>
            <summary>探索课程</summary>
            <ul>
              {categories.data?.items.map((category) => (
                <li key={category.categoryId}>
                  <Link to="/courses" search={{ category: category.categoryId }} onClick={close}>
                    {category.name}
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
          <Link to="/courses" search={{}} onClick={close}>
            搜索课程
          </Link>
          <Link to="/questions" onClick={close}>
            问答
          </Link>
          {signedIn ? (
            <Link to="/feedback" onClick={close}>
              我的反馈
            </Link>
          ) : null}
          {teacher ? (
            <>
              <Link to="/teacher" onClick={close}>
                教师工作区
              </Link>
              <Link to="/maintenance" onClick={close}>
                维护待办
              </Link>
            </>
          ) : null}
        </>
      )}
    </NavigationDrawer>
  );
}
