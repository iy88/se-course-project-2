package io.github.iy88.project2.search.query;

import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.contracts.course.LearningPorts;
import io.github.iy88.project2.search.query.SearchDtos.AccessSummary;
import io.github.iy88.project2.search.query.SearchDtos.CategoryList;
import io.github.iy88.project2.search.query.SearchDtos.CourseCategory;
import io.github.iy88.project2.search.query.SearchDtos.CourseDiscoveryItem;
import io.github.iy88.project2.search.query.SearchDtos.DiscoveryPage;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public final class CourseDiscoveryService {
    private static final int SCAN = 100;
    private final CoursePorts courses;
    private final LearningPorts.CourseCounts counts;

    public CourseDiscoveryService(CoursePorts courses, LearningPorts.CourseCounts counts) {
        this.courses = courses;
        this.counts = counts;
    }

    public CategoryList categories() {
        List<CoursePorts.BrowseCourse> active = browseAll();
        if (active.isEmpty()) {
            return new CategoryList(List.of());
        }
        LinkedHashSet<UUID> ids = new LinkedHashSet<>();
        for (CoursePorts.BrowseCourse course : active) {
            if (course.active().categoryId() != null) {
                ids.add(course.active().categoryId());
            }
        }
        Map<UUID, String> names = categoryNames(active);
        List<CourseCategory> items = new ArrayList<>();
        for (UUID id : ids) {
            String name = names.get(id);
            if (name != null) {
                items.add(new CourseCategory(id, name));
            }
        }
        items.sort(Comparator.comparing(CourseCategory::name).thenComparing(item -> item.categoryId().toString()));
        return new CategoryList(items);
    }

    public DiscoveryPage discover(UUID categoryId, int limit) {
        List<CoursePorts.BrowseCourse> active = browse(categoryId, SCAN);
        active = active.stream().filter(course -> categoryId.equals(course.active().categoryId()))
                .sorted(Comparator.comparing((CoursePorts.BrowseCourse course) -> course.active().firstPublishedAt(),
                                Comparator.nullsLast(Comparator.reverseOrder()))
                        .thenComparing(course -> course.active().courseId().toString()))
                .limit(limit).toList();
        Map<UUID, String> names = categoryNames(active);
        Map<UUID, Long> studentCounts = readCounts(active);
        List<CourseDiscoveryItem> items = new ArrayList<>();
        for (CoursePorts.BrowseCourse course : active) {
            Long studentCount = studentCounts.get(course.active().courseId());
            items.add(new CourseDiscoveryItem(course.active().courseId(), course.name(), course.intro(),
                    category(course.active().categoryId(), names), course.active().tagIds(), course.cover(),
                    studentCount == null ? null : new AccessSummary(studentCount)));
        }
        return new DiscoveryPage(items);
    }

    private List<CoursePorts.BrowseCourse> browseAll() {
        List<CoursePorts.BrowseCourse> items = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        String cursor = null;
        while (true) {
            var result = page(null, SCAN, cursor);
            items.addAll(result.items());
            if (items.size() > 10_000) {
                throw new SearchExceptions.DiscoveryUnavailable();
            }
            String next = result.nextCursor();
            if (next == null) {
                return items;
            }
            if (!seen.add(next)) {
                throw new SearchExceptions.DiscoveryUnavailable();
            }
            cursor = next;
        }
    }

    private List<CoursePorts.BrowseCourse> browse(UUID categoryId, int limit) {
        return page(categoryId, limit, null).items();
    }

    private CoursePorts.BrowsePage page(UUID categoryId, int limit, String cursor) {
        if (courses == null) {
            throw new SearchExceptions.DiscoveryUnavailable();
        }
        try {
            return courses.browse(new CoursePorts.BrowseFilter(categoryId, null, cursor, limit));
        } catch (RuntimeException failure) {
            throw new SearchExceptions.DiscoveryUnavailable(failure);
        }
    }

    private Map<UUID, String> categoryNames(List<CoursePorts.BrowseCourse> active) {
        if (active.isEmpty()) {
            return Map.of();
        }
        try {
            CoursePorts.ActiveProjection projection = courses.activeProjection(
                    active.stream().map(course -> course.active().courseId()).toList(), List.of());
            Map<UUID, String> names = new HashMap<>();
            for (CoursePorts.DirectoryEntry category : projection.categories()) {
                names.put(category.id(), category.name());
            }
            return names;
        } catch (RuntimeException failure) {
            throw new SearchExceptions.DiscoveryUnavailable(failure);
        }
    }

    private Map<UUID, Long> readCounts(List<CoursePorts.BrowseCourse> active) {
        if (counts == null || active.isEmpty()) {
            return Map.of();
        }
        try {
            LearningPorts.Counts result = counts.getCourseCounts(
                    active.stream().map(course -> course.active().courseId()).toList());
            Map<UUID, Long> values = new HashMap<>();
            for (LearningPorts.Count count : result.items()) {
                if (count.studentCount() >= 0) {
                    values.put(count.courseId(), count.studentCount());
                }
            }
            return values;
        } catch (RuntimeException unavailable) {
            // A missing statistic hides the number; it never becomes a zero.
            return Map.of();
        }
    }

    private static CourseCategory category(UUID categoryId, Map<UUID, String> names) {
        if (categoryId == null) {
            return null;
        }
        String name = names.get(categoryId);
        return name == null ? null : new CourseCategory(categoryId, name);
    }
}
