import { parseCourseReadingPath } from "@project2/api-client";
import { Link, useRouterState } from "@tanstack/react-router";
import { NavigationDrawer } from "@project2/ui/shell";
import { useQuery } from "@tanstack/react-query";
import { api } from "../api";
import { useCourseDetail, useCourseOutline } from "../hooks/use-course-reading";
import { useCoursePosition } from "../hooks/use-recent-learning";
import { CourseTocList } from "./reading/CourseToc";
import { ReadingLink } from "./reading/ReadingLink";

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
          {signedIn ? (
            <Link to="/semantic-network" search={{}} onClick={close}>
              课程网络
            </Link>
          ) : null}
          <Link to={signedIn ? "/qa" : "/questions"} onClick={close}>
            问答
          </Link>
          {teacher ? (
            <Link to="/teacher" onClick={close}>
              教师工作区
            </Link>
          ) : null}
          <MobileCourseToc signedIn={signedIn} close={close} />
        </>
      )}
    </NavigationDrawer>
  );
}

/** The reading outline lives in the navigation drawer on narrow screens. */
function MobileCourseToc({ signedIn, close }: { signedIn: boolean; close: () => void }) {
  const pathname = useRouterState({ select: (state) => state.location.pathname });
  const reading = parseCourseReadingPath(pathname);
  const courseId = reading?.courseId;
  const enabled = signedIn && courseId !== undefined;
  const outline = useCourseOutline(courseId ?? "", enabled);
  const detail = useCourseDetail(courseId ?? "", enabled);

  const currentSectionId = reading && "sectionId" in reading ? reading.sectionId : undefined;
  const { resume } = useCoursePosition(courseId ?? "", currentSectionId ? undefined : outline.data);
  if (!courseId) return null;

  return (
    <nav className="mobile-course-toc" aria-label="课程目录">
      <p className="mobile-course-toc-title">课程目录</p>
      {outline.data ? (
        <>
          {detail.data ? (
            <p className="reading-toc-course">
              <ReadingLink
                courseId={courseId}
                onNavigate={close}
                ariaCurrent={!currentSectionId && !resume ? "page" : undefined}
              >
                {detail.data.name}
              </ReadingLink>
            </p>
          ) : null}
          <CourseTocList
            courseId={courseId}
            outline={outline.data}
            currentSectionId={currentSectionId}
            resumeSectionId={resume?.sectionId}
            onNavigate={close}
          />
        </>
      ) : (
        <p className="muted">{outline.isPending ? "正在加载课程目录…" : "课程目录加载失败。"}</p>
      )}
    </nav>
  );
}
