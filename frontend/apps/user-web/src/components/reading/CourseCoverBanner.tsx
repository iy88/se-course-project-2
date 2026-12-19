import { useState } from "react";

/** Course cover shared by the course home and the section reading page. */
export function CourseCoverBanner({ courseId }: { courseId: string }) {
  const [failed, setFailed] = useState(false);
  if (failed) return null;
  return (
    <div className="reading-hero">
      <img
        className="reading-hero-image"
        src={`/api/v1/public/course-covers/${encodeURIComponent(courseId)}`}
        alt=""
        onError={() => setFailed(true)}
      />
    </div>
  );
}
