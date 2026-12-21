import { qaEntryHref, type QaRouteSearch } from "@project2/api-client";
import "./qa-entries.css";

type Props = {
  courseId?: string;
  sectionId?: string;
  materialVersionId?: string;
  label?: string;
  className?: string;
};

function defaultLabel(courseId?: string, sectionId?: string, materialVersionId?: string): string {
  if (materialVersionId) return "就本资料提问";
  if (sectionId) return "就本节提问";
  if (courseId) return "就本课程提问";
  return "进入问答";
}

/**
 * Shared entry link for course, section and material surfaces. The destination is always built by
 * the shared QA route builder so origin identifiers stay aligned with QA-01.
 */
export function QaEntryLink({
  courseId,
  sectionId,
  materialVersionId,
  label,
  className = "button button-secondary qa-entry-link",
}: Props) {
  const search: QaRouteSearch = {
    ...(courseId ? { courseId } : {}),
    ...(sectionId ? { sectionId } : {}),
    ...(materialVersionId ? { materialVersionId } : {}),
  };
  return (
    <a href={qaEntryHref(search)} className={className} data-qa-entry="true">
      {label ?? defaultLabel(courseId, sectionId, materialVersionId)}
    </a>
  );
}

/**
 * Button variant for surfaces whose own visual contract reserves anchors for opening the
 * material. Navigation still goes through the shared QA entry route builder.
 */
export function QaEntryButton({
  courseId,
  sectionId,
  materialVersionId,
  label,
  className = "button button-secondary button-sm qa-entry-link",
}: Props) {
  const search: QaRouteSearch = {
    ...(courseId ? { courseId } : {}),
    ...(sectionId ? { sectionId } : {}),
    ...(materialVersionId ? { materialVersionId } : {}),
  };
  return (
    <button
      type="button"
      className={className}
      data-qa-entry="true"
      onClick={() => window.location.assign(qaEntryHref(search))}
    >
      {label ?? defaultLabel(courseId, sectionId, materialVersionId)}
    </button>
  );
}
