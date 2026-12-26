package io.github.iy88.project2.contracts.course;

import java.util.UUID;

/** Only the active paper can supply QA context. No answer keys cross this boundary. */
public interface PracticeSource {
    record Context(UUID contentId, String courseName, String intro, String sectionTitle, String text) { }

    Context context(UUID courseId, UUID sectionId, UUID versionId, Integer questionIndex);
}
