package io.github.iy88.project2.material.kernel;

import java.util.List;

/** Internal paging contract; the HTTP layer resolves and validates page sizes. */
public record PageQuery(int page, int size) {
    public int offset() {
        return (page - 1) * size;
    }

    public static PageQuery of(Integer page, Integer size, int defaultSize, int maxSize) {
        int resolvedSize = size == null ? Math.min(defaultSize, maxSize) : size;
        if (resolvedSize < 1 || resolvedSize > maxSize) {
            throw new MaterialFailure(400, "INVALID_REQUEST", "Invalid page size.");
        }
        int resolvedPage = page == null ? 1 : page;
        if (resolvedPage < 1) {
            throw new MaterialFailure(400, "INVALID_REQUEST", "Invalid page number.");
        }
        return new PageQuery(resolvedPage, resolvedSize);
    }

    public <T> ResultPage<T> result(List<T> items, long total) {
        return new ResultPage<>(items, total, page, size);
    }

    public record ResultPage<T>(List<T> items, long total, int page, int size) { }
}
