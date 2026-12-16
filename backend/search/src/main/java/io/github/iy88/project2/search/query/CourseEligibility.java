package io.github.iy88.project2.search.query;

import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.contracts.course.MaterialPorts;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Reads the courses and materials that may be searched now. The business ports are the only source of
 * eligibility; a failed or oversized read makes search unavailable instead of returning a part of it.
 */
final class CourseEligibility {
    private static final int ELIGIBLE_SCAN_LIMIT = 10_000;
    private final CoursePorts courses;
    private final MaterialPorts materials;

    CourseEligibility(CoursePorts courses, MaterialPorts materials) {
        this.courses = courses;
        this.materials = materials;
    }

    /** Online courses that pass the filters, by course id. */
    Map<UUID, CoursePorts.BrowseCourse> eligible(UUID categoryId, List<UUID> tags) {
        Map<UUID, CoursePorts.BrowseCourse> eligible = new LinkedHashMap<>();
        for (CoursePorts.BrowseCourse course : browseAll(categoryId, tags)) {
            if (matches(course.active(), categoryId, tags)) {
                eligible.put(course.active().courseId(), course);
            }
        }
        return eligible;
    }

    List<CoursePorts.BrowseCourse> browseAll(UUID categoryId, List<UUID> tags) {
        if (courses == null) {
            throw new SearchExceptions.SearchUnavailable();
        }
        List<CoursePorts.BrowseCourse> items = new java.util.ArrayList<>();
        Set<String> seen = new HashSet<>();
        String cursor = null;
        while (true) {
            CoursePorts.BrowsePage result;
            try {
                result = courses.browse(new CoursePorts.BrowseFilter(categoryId, tags, cursor, 100));
            } catch (RuntimeException failure) {
                throw new SearchExceptions.SearchUnavailable(failure);
            }
            items.addAll(result.items());
            if (items.size() > ELIGIBLE_SCAN_LIMIT) {
                throw new SearchExceptions.SearchUnavailable();
            }
            cursor = result.nextCursor();
            if (cursor == null) {
                return items;
            }
            if (!seen.add(cursor)) {
                throw new SearchExceptions.SearchUnavailable();
            }
        }
    }

    /** Versions of the materials that are available now, by material id. */
    Map<UUID, MaterialPorts.ActiveMaterial> currentMaterials(List<UUID> materialIds) {
        if (materialIds.isEmpty()) {
            return Map.of();
        }
        if (materials == null) {
            throw new SearchExceptions.SearchUnavailable();
        }
        List<MaterialPorts.ActiveMaterial> active;
        try {
            active = materials.activeProjection(materialIds);
        } catch (RuntimeException failure) {
            throw new SearchExceptions.SearchUnavailable(failure);
        }
        Map<UUID, MaterialPorts.ActiveMaterial> current = new HashMap<>();
        for (MaterialPorts.ActiveMaterial material : active) {
            current.put(material.materialId(), material);
        }
        return current;
    }

    Map<UUID, String> categoryNames(List<CoursePorts.BrowseCourse> courses) {
        if (courses.isEmpty()) {
            return Map.of();
        }
        try {
            CoursePorts.ActiveProjection projection = this.courses.activeProjection(
                    courses.stream().map(course -> course.active().courseId()).toList(), List.of());
            Map<UUID, String> names = new HashMap<>();
            for (CoursePorts.DirectoryEntry category : projection.categories()) {
                names.put(category.id(), category.name());
            }
            return names;
        } catch (RuntimeException failure) {
            throw new SearchExceptions.SearchUnavailable(failure);
        }
    }

    static boolean matches(CoursePorts.ActiveCourse course, UUID categoryId, List<UUID> tags) {
        if (categoryId != null && !categoryId.equals(course.categoryId())) {
            return false;
        }
        return tags.isEmpty() || !Collections.disjoint(tags, course.tagIds());
    }

    static List<UUID> normalizeTags(List<UUID> tags) {
        if (tags == null) {
            return List.of();
        }
        return tags.stream().filter(Objects::nonNull).distinct().toList();
    }
}
