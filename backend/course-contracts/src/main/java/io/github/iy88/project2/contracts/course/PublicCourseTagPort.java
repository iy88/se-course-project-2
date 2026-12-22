package io.github.iy88.project2.contracts.course;

import java.util.List;
import java.util.UUID;

/** Reads approved, enabled tags currently used by public courses in the requested category scope. */
public interface PublicCourseTagPort {
    record Filter(UUID categoryId, String cursor, int limit) { }

    record Page(List<CoursePorts.DirectoryEntry> items, String nextCursor) { }

    /**
     * Returns distinct entries in ascending ID order. Cursors are scoped to the filter category.
     * Renames become visible under the same ID once publication commits the new directory name.
     * @throws CourseDirectoryRequestException if the filter or cursor cannot be used
     */
    Page list(Filter filter);
}
