package io.github.iy88.project2.http;

import java.util.List;
import java.util.Set;
import org.springframework.http.HttpStatus;

public record PageRequest(int page, int size, List<Sort> order) {
    public static PageRequest parse(Integer page, Integer size, String sort, Set<String> fields,
            String primaryKey, PaginationLimits limits) {
        int number = page == null ? 1 : page;
        int limit = limits.resolve(size);
        if (number < 1) {
            throw new ApiFailure(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "Invalid page or size.");
        }
        var tieBreaker = new Sort(primaryKey, Direction.ASC);
        if (sort == null) {
            return new PageRequest(number, limit, List.of(tieBreaker));
        }
        String[] parts = sort.split(",", -1);
        if (parts.length != 2 || !fields.contains(parts[0]) || !Set.of("asc", "desc").contains(parts[1])) {
            throw new ApiFailure(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "Invalid sort.");
        }
        var requested = new Sort(parts[0], "asc".equals(parts[1]) ? Direction.ASC : Direction.DESC);
        return new PageRequest(number, limit, primaryKey.equals(requested.field())
                ? List.of(requested) : List.of(requested, tieBreaker));
    }

    public long offset() {
        return (page - 1L) * size;
    }

    public <T> Page<T> result(List<T> items, long total) {
        return new Page<>(List.copyOf(items), page, size, total);
    }

    public record Sort(String field, Direction direction) { }

    public enum Direction {
        ASC,
        DESC
    }
}
