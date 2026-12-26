package io.github.iy88.project2.contracts.course;

import java.util.List;
import java.util.UUID;

/** Only the active paper can supply QA context. No answer keys cross this boundary. */
public interface PracticeSource {
    record Question(int number, String stem, List<String> options) {
        public Question {
            options = List.copyOf(options);
        }
    }

    record Context(UUID contentId, String courseName, String intro, String sectionTitle, List<Question> questions) {
        public Context {
            questions = List.copyOf(questions);
        }
    }

    Context context(UUID courseId, UUID sectionId, UUID versionId, Integer questionIndex);
}
