import { qaEntryHref } from "@project2/api-client";

export function QuestionIcon() {
  return (
    <svg viewBox="0 0 24 24" aria-hidden="true">
      <path d="M21 11.5a9 9 0 0 1-9 9 10 10 0 0 1-4.1-.95L3 21l1.45-4.9A9 9 0 1 1 21 11.5Z" />
      <path d="M9.6 9a2.45 2.45 0 1 1 3.75 2.06C12.35 11.7 12 12 12 13m0 3h.01" />
    </svg>
  );
}

export function QaEntryLink({ courseId, sectionId }: { courseId: string; sectionId?: string }) {
  return (
    <a
      href={qaEntryHref({ courseId, sectionId })}
      className="reading-action reading-question"
      aria-label={sectionId ? "就本节提问" : "就本课程提问"}
      data-qa-entry="true"
    >
      <QuestionIcon />
      提问
    </a>
  );
}

// Material references reserve anchors for opening the underlying file.
export function QaEntryButton({
  courseId,
  sectionId,
  materialVersionId,
}: {
  courseId: string;
  sectionId?: string;
  materialVersionId: string;
}) {
  return (
    <button
      type="button"
      className="reading-action reading-question"
      aria-label="就本资料提问"
      data-qa-entry="true"
      onClick={() =>
        window.location.assign(qaEntryHref({ courseId, sectionId, materialVersionId }))
      }
    >
      <QuestionIcon />
    </button>
  );
}
