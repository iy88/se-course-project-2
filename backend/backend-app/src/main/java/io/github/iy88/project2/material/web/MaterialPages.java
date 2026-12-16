package io.github.iy88.project2.material.web;

import io.github.iy88.project2.http.ApiFailure;
import io.github.iy88.project2.http.PaginationLimits;

import io.github.iy88.project2.material.kernel.PageQuery;

import org.springframework.http.HttpStatus;

/** Shared page parsing for material endpoints; the configured maximum is enforced centrally. */
final class MaterialPages {
    private MaterialPages() { }

    static PageQuery parse(Integer page, Integer size, PaginationLimits limits) {
        int resolvedSize = limits.resolve(size);
        int resolvedPage = page == null ? 1 : page;
        if (resolvedPage < 1) {
            throw new ApiFailure(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "Invalid page number.");
        }
        return new PageQuery(resolvedPage, resolvedSize);
    }
}
