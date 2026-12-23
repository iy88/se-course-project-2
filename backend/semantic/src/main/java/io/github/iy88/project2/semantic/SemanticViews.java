package io.github.iy88.project2.semantic;

import io.github.iy88.project2.contracts.semantic.SemanticCourseCatalogPort.CourseEntry;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class SemanticViews {
    private SemanticViews() { }

    public enum Availability { READY, EMPTY, UPDATING }
    public record Reason(String reasonType, UUID courseId, UUID sectionId, String title) { }
    public record Category(UUID categoryId, String name) {
        static Category from(CourseEntry course) {
            return course.categoryId() == null || course.categoryName() == null ? null
                    : new Category(course.categoryId(), course.categoryName());
        }
    }
    public record AccessSummary(long studentCount) { }
    public record Item(UUID courseId, String name, String intro, Category category, List<UUID> tagIds,
            String cover, AccessSummary accessSummary, int rank, Reason reason) { }
    public record Recommendations(Availability recommendationAvailability, Instant computedAt, List<Item> items) { }

    public record Node(String nodeKey, String nodeType, UUID courseId, UUID sectionId, UUID chapterId,
            UUID contentId, String title, String courseTitle, String chapterTitle, Category category) { }
    public record Edge(String source, String target, String edgeType, Double similarity) { }
    public record Graph(Availability networkAvailability, UUID projectionId, Instant computedAt,
            List<Node> nodes, List<Edge> edges, String nextCursor, double minimumSimilarity) { }
    public record NodePage(List<Node> items, String nextCursor) { }
    public record Scope(UUID course, UUID section, boolean cross, UUID focusCourse) { }
    public static class Unavailable extends RuntimeException { }
    public static class Changed extends RuntimeException { }
    public static class Missing extends RuntimeException { }
    public static class Invalid extends RuntimeException { }
    public static class Forbidden extends RuntimeException { }
}
