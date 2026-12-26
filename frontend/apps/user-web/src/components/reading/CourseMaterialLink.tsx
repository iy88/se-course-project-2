import { useState, type MouseEvent, type ReactNode } from "react";

function materialOpenHref(
  materialId: string,
  courseId: string,
  visitId: string,
  versionId?: string,
) {
  const query = new URLSearchParams({ source: "COURSE_PAGE", courseId, visitId });
  if (versionId) query.set("versionId", versionId);
  return `/api/v1/materials/${encodeURIComponent(materialId)}/open?${query}`;
}

export function CourseMaterialLink({
  materialId,
  courseId,
  versionId,
  className,
  children,
}: {
  materialId: string;
  courseId: string;
  versionId?: string;
  className?: string;
  children: ReactNode;
}) {
  const [visitId, setVisitId] = useState(() => crypto.randomUUID());
  function refreshHref(event: MouseEvent<HTMLAnchorElement>) {
    const next = crypto.randomUUID();
    setVisitId(next);
    event.currentTarget.href = materialOpenHref(materialId, courseId, next, versionId);
  }
  return (
    <a
      href={materialOpenHref(materialId, courseId, visitId, versionId)}
      target="_blank"
      rel="noopener noreferrer"
      className={className}
      onClick={refreshHref}
      onAuxClick={refreshHref}
    >
      {children}
    </a>
  );
}
