package io.github.iy88.project2.course.web;

import io.github.iy88.project2.course.CourseFailure;
import io.github.iy88.project2.http.ApiErrorAdvice;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;

/** Maps course domain failures onto the shared {code,message,details?,traceId?} envelope. */
@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
class CourseErrorAdvice {
    @ExceptionHandler({org.springframework.dao.DataAccessException.class,
            jakarta.persistence.PersistenceException.class})
    ResponseEntity<ApiErrorAdvice.ErrorBody> dataAccess(WebRequest request) {
        return ResponseEntity.status(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE)
                .body(new ApiErrorAdvice.ErrorBody("DEPENDENCY_UNAVAILABLE",
                        "A required dependency is unavailable.", null, ApiErrorAdvice.traceId(request)));
    }

    @ExceptionHandler(CourseFailure.class)
    ResponseEntity<ApiErrorAdvice.ErrorBody> courseFailure(CourseFailure failure, WebRequest request) {
        return ResponseEntity.status(failure.status()).body(new ApiErrorAdvice.ErrorBody(failure.code(),
                failure.getMessage(), failure.details(), ApiErrorAdvice.traceId(request)));
    }
}
