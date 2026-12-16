package io.github.iy88.project2.statistics.web;

import io.github.iy88.project2.http.ApiErrorAdvice;
import io.github.iy88.project2.statistics.LearningFailure;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;

/** Maps learning aggregate failures onto the shared API error envelope. */
@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
public class LearningErrorAdvice {

    @ExceptionHandler(LearningFailure.class)
    ResponseEntity<ApiErrorAdvice.ErrorBody> learningFailure(LearningFailure failure, WebRequest request) {
        return ResponseEntity.status(failure.status()).body(new ApiErrorAdvice.ErrorBody(failure.code(),
                failure.getMessage(), null, ApiErrorAdvice.traceId(request)));
    }
}
