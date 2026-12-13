package io.github.iy88.project2.search.query;

import java.util.List;

/**
 * Overflow-safe window over the bounded snapshot. The total is the number of courses that can be
 * paged, not the number of matches in the index, and a page beyond it is an invalid request.
 */
record SnapshotWindow(int page, int size, int total, long offset) {
    static SnapshotWindow of(int page, int size, int total) {
        if (page < 1 || size < 1) {
            throw new SearchExceptions.InvalidSearchRequest("Invalid search page or size.");
        }
        long start = (page - 1L) * size;
        if (total == 0) {
            if (page != 1) {
                throw new SearchExceptions.InvalidSearchRequest(
                        "The search result has no further pages.");
            }
            return new SnapshotWindow(page, size, 0, 0);
        }
        if (start >= total) {
            throw new SearchExceptions.InvalidSearchRequest(
                    "The requested search page is outside the result.");
        }
        return new SnapshotWindow(page, size, total, start);
    }

    boolean hasNext() {
        return offset + size < total;
    }

    <T> List<T> slice(List<T> items) {
        int from = (int) offset;
        int to = (int) Math.min(items.size(), offset + size);
        return List.copyOf(items.subList(from, to));
    }
}
