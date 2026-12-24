package io.github.iy88.project2.contracts.semantic;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface SemanticCourseCatalogPort {
    List<CourseEntry> readCurrent(Collection<UUID> courseIds);

    List<CourseEntry> readCurrent(UUID accountId, Collection<UUID> courseIds);

    List<CourseEntry> scanCurrent(UUID afterCourseId, int limit);

    /** IDs only. The contents remain private until a successful publication event. */
    List<UUID> scanPendingFirstPublications(UUID afterCourseId, int limit);

    List<Node> validateNodes(UUID accountId, Collection<NodeKey> keys);

    List<String> searchTitles(UUID accountId, String query, UUID courseId, String afterNodeKey, int limit);

    record CourseEntry(UUID courseId, UUID contentId, long publicationEpoch, String title, String intro,
            String coverUrl, UUID categoryId, String categoryName, List<UUID> tagIds,
            Instant firstPublishedAt, List<Section> sections) { }

    record Section(UUID chapterId, String chapterTitle, UUID sectionId, String title) { }

    record NodeKey(UUID courseId, UUID sectionId, UUID contentId) { }

    record Node(NodeKey key, UUID chapterId, String title) { }
}
