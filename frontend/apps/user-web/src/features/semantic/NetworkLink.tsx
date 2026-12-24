import { Link } from "@tanstack/react-router";

export function NetworkLink({ courseId, sectionId }: { courseId: string; sectionId?: string }) {
  return (
    <Link
      to="/semantic-network"
      search={{ courseId, sectionId }}
      className="reading-action semantic-reading-link"
      aria-label="章节网络"
      title="章节网络"
    >
      <svg viewBox="0 0 24 24" aria-hidden="true">
        <path d="m6 8 5 4m3 0 4-4m-6 7v4" />
        <circle cx="5" cy="6" r="2.5" />
        <circle cx="19" cy="6" r="2.5" />
        <circle cx="12" cy="13" r="2.5" />
        <circle cx="12" cy="21" r="2" />
      </svg>
      章节网络
    </Link>
  );
}
