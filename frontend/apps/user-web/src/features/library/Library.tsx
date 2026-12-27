import { Link } from "@tanstack/react-router";
import { NavigationIcon } from "@project2/ui/shell";
import type { Identity } from "../../identity";
import { sessionIdentity, useSessionState } from "../../session";
import { SavedCourses, PracticeList, MistakeList } from "./LibraryContents";
import type { LibraryProps } from "./queries";
import "./library.css";

function Favorites(props: LibraryProps) {
  return (
    <>
      <section className="shelf-saved">
        <h2>课程</h2>
        <SavedCourses {...props} />
      </section>
      <section className="shelf-saved">
        <h2>练习</h2>
        <PracticeList {...props} favorites />
      </section>
    </>
  );
}
const sections = [
  { path: "/favorites", label: "我的收藏", icon: "star", Content: Favorites },
  { path: "/practice-history", label: "练习记录", icon: "check", Content: PracticeList },
  { path: "/mistakes", label: "错题本", icon: "book", Content: MistakeList },
] as const;
type Destination = (typeof sections)[number]["path"];

function ShelfIcon({ icon }: { icon: (typeof sections)[number]["icon"] }) {
  const paths = {
    star: "m12 2.6 3 6.1 6.7 1-4.85 4.7L18 21l-6-3.15L6 21l1.15-6.6L2.3 9.7l6.7-1Z",
    check: "M9 5H5v16h14V5h-4M9 3h6v4H9zM8 13l3 3 5-6",
    book: "M6 3h14v18H6a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2ZM8 3v18m4-12h4m-4 4h3",
  };
  return (
    <svg viewBox="0 0 24 24" aria-hidden="true" className={`shelf-icon shelf-icon-${icon}`}>
      <path d={paths[icon]} />
    </svg>
  );
}
export function LibraryPreview({ identity }: { identity: Identity }) {
  return (
    <div className="shelf-preview">
      {sections.map(({ path, label, icon, Content }) => (
        <section key={path} aria-label={label} className="panel shelf">
          <header>
            <h2>
              <ShelfIcon icon={icon} />
              {label}
            </h2>
            <Link to={path} aria-label={`查看全部${label}`}>
              全部 <NavigationIcon name="forward" />
            </Link>
          </header>
          <Content identity={identity} compact />
        </section>
      ))}
    </div>
  );
}
export function LibraryPage({ path }: { path: Destination }) {
  const identity = sessionIdentity(useSessionState());
  const section = sections.find((s) => s.path === path);
  if (!identity || !section) return null;
  const { Content, label, icon } = section;
  return (
    <section className="page shelf-page">
      <header className="page-head">
        <Link to="/dashboard" className="shelf-back">
          <NavigationIcon name="back" />
          学习空间
        </Link>
        <h1>
          <ShelfIcon icon={icon} />
          {label}
        </h1>
      </header>
      <div className="panel shelf">
        <Content key={identity.accountId + identity.session.issuedAt} identity={identity} />
      </div>
    </section>
  );
}
