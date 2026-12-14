package io.github.iy88.project2.course.web;

import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.core.security.session.SessionAccess;
import io.github.iy88.project2.course.CourseSupport;
import io.github.iy88.project2.http.ApiFailure;
import io.github.iy88.project2.http.PaginationLimits;
import org.springframework.http.HttpStatus;

final class CourseWebSupport {
    private CourseWebSupport() {
    }

    static CourseSupport.Actor actor(SessionAccess.Identity identity) {
        AccessLevel level = identity.accessLevel();
        return new CourseSupport.Actor(identity.accountId(), level.name(), level == AccessLevel.ADMIN);
    }

    static int page(Integer page) {
        if (page == null) {
            return 1;
        }
        if (page < 1) {
            throw new ApiFailure(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "Invalid page.");
        }
        return page;
    }

    static int size(PaginationLimits limits, Integer size) {
        return limits.resolve(size);
    }
}
