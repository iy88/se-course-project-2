package io.github.iy88.project2.http;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
public final class PaginationLimits {
    private static final int DEFAULT_PAGE_SIZE = 20;

    private final int maxItems;

    public PaginationLimits(@Value("${PAGINATION_MAX_ITEMS:100}") int maxItems) {
        if (maxItems < 1) {
            throw new IllegalArgumentException("PAGINATION_MAX_ITEMS must be a positive integer.");
        }
        this.maxItems = maxItems;
    }

    public int resolve(Integer requested) {
        if (requested == null) {
            return Math.min(DEFAULT_PAGE_SIZE, maxItems);
        }
        if (requested < 1 || requested > maxItems) {
            throw new ApiFailure(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "Invalid page size or limit.");
        }
        return requested;
    }
}
