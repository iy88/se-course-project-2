package io.github.iy88.project2.course;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class PracticeViews {
    private PracticeViews() { }

    public record Question(String kind, String stem, List<String> options) { }

    public record Item(String kind, String stem, List<String> options, Integer answer) {
        Question question() {
            return new Question(kind, stem, options);
        }
    }

    public record Draft(UUID sectionId, List<Item> questions) { }

    public record Edit(Long draftRevision, UUID sectionId, List<Item> questions) { }

    public record Submission(UUID versionId, List<Integer> selections) { }

    public record Favorite(UUID sectionId, Boolean saved) { }

    public record Target(UUID courseId, String courseName, UUID sectionId, String sectionTitle,
            UUID contentId, UUID versionId, long contentRevision) { }

    public record Paper(Target target, List<Question> questions, boolean favorite) { }

    public record Summary(Target target, UUID attemptId, Instant recordedAt, Integer correctCount, int total) { }

    public record Page(List<Summary> items, int page, int size, long total) { }

    public record Result(Summary summary, List<Integer> selections, List<Item> questions) { }

    public record Saved(Boolean saved) { }

    public record SavedCourse(UUID courseId, String name, String intro, Instant savedAt) { }

    public record SavedPage(List<SavedCourse> items, int page, int size, long total) { }
}
