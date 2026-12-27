package io.github.iy88.project2.course;

import io.github.iy88.project2.contracts.semantic.SemanticAccountPort;
import io.github.iy88.project2.contracts.semantic.SemanticCourseCatalogPort;
import io.github.iy88.project2.core.cache.ProjectionCache;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** Published-course metadata and viewer checks for semantic readers. */
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class SemanticCourseCatalog implements SemanticCourseCatalogPort {
    @Autowired(required = false)
    private ProjectionCache cache = ProjectionCache.DIRECT;

    private static final int MAX_PAGE_SIZE = 1000;
    private final CourseRepository repo;
    private final SemanticAccountPort accounts;

    public SemanticCourseCatalog(CourseRepository repo, SemanticAccountPort accounts) {
        this.repo = repo;
        this.accounts = accounts;
    }

    @Override
    public List<CourseEntry> readCurrent(Collection<UUID> courseIds) {
        return entries(repo.publishedCourses(List.copyOf(courseIds)));
    }

    @Override
    public List<CourseEntry> readCurrent(UUID accountId, Collection<UUID> courseIds) {
        // The current course read policy allows students to read every published course.
        return permitted(accountId) ? readCurrent(courseIds) : List.of();
    }

    @Override
    public List<CourseEntry> scanCurrent(UUID afterCourseId, int limit) {
        if (limit < 1 || limit > MAX_PAGE_SIZE) {
            throw new IllegalArgumentException("Invalid semantic course page size");
        }
        return entries(repo.scanPublishedCourses(afterCourseId, limit));
    }

    @Override
    public List<UUID> scanPendingFirstPublications(UUID afterCourseId, int limit) {
        if (limit < 1 || limit > MAX_PAGE_SIZE) {
            throw new IllegalArgumentException("Invalid semantic course page size");
        }
        return repo.scanPendingFirstPublications(afterCourseId, limit);
    }

    @Override
    public List<Node> validateNodes(UUID accountId, Collection<NodeKey> keys) {
        var byCourse = readCurrent(accountId, keys.stream().map(NodeKey::courseId).distinct().toList()).stream()
                .collect(Collectors.toMap(CourseEntry::courseId, Function.identity()));
        List<Node> result = new ArrayList<>();
        for (NodeKey key : keys) {
            CourseEntry course = byCourse.get(key.courseId());
            if (course == null || !Objects.equals(key.contentId(), course.contentId())) {
                continue;
            }
            if (key.sectionId() == null) {
                result.add(new Node(key, null, course.title()));
            } else {
                course.sections().stream().filter(section -> section.sectionId().equals(key.sectionId()))
                        .findFirst().ifPresent(section -> result.add(new Node(key, section.chapterId(), section.title())));
            }
        }
        return List.copyOf(result);
    }

    @Override
    public List<String> searchTitles(UUID accountId, String query, UUID courseId, String afterNodeKey, int limit) {
        if (limit < 1 || limit > MAX_PAGE_SIZE) {
            throw new IllegalArgumentException("Invalid semantic title page size");
        }
        if (!permitted(accountId)) {
            return List.of();
        }
        List<String> matches = new ArrayList<>(repo.searchCourseTitles(query, courseId, afterNodeKey, limit));
        if (matches.size() < limit) {
            matches.addAll(repo.searchSectionTitles(query, courseId, afterNodeKey, limit - matches.size()));
        }
        return List.copyOf(matches);
    }

    private boolean permitted(UUID accountId) {
        return accountId != null && accounts.eligibleAccounts(List.of(accountId)).contains(accountId);
    }

    private List<CourseEntry> entries(List<CoursePublicRow> rows) {
        if (rows.isEmpty()) {
            return List.of();
        }
        List<UUID> ids = rows.stream().map(CoursePublicRow::contentId).toList();
        Map<UUID, List<Section>> sections = cache.load("course-section-titles", ids, Section.class,
                this::sectionTitles);
        Map<UUID, String> names = repo.activeCategories().stream()
                .collect(Collectors.toMap(category -> category.id, category -> category.name));
        var tags = CourseCatalogRepository.publishedTags(repo, cache, rows);
        return rows.stream().map(row -> new CourseEntry(row.courseId(), row.contentId(), row.publicationEpoch(),
                row.name(), row.intro(), CourseCoverUrls.publicUrl(row.courseId(), row.coverObjectKey()),
                row.categoryId(), names.get(row.categoryId()), List.copyOf(tags.getOrDefault(row.contentId(), List.of())),
                row.firstPublishedAt(), List.copyOf(sections.getOrDefault(row.contentId(), List.of())))).toList();
    }

    private Map<UUID, List<Section>> sectionTitles(List<UUID> ids) {
        Map<UUID, List<Section>> sections = new HashMap<>();
        for (SectionRow row : repo.sectionTitlesForContents(ids)) {
            sections.computeIfAbsent(row.contentId(), ignored -> new ArrayList<>())
                    .add(new Section(row.chapterId(), row.chapterTitle(), row.sectionId(), row.title()));
        }
        return sections;
    }

    public record SectionRow(UUID contentId, UUID chapterId, String chapterTitle, UUID sectionId, String title) { }
}
