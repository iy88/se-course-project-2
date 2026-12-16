package io.github.iy88.project2.material.web;

import io.github.iy88.project2.http.ApiErrorAdvice;

import io.github.iy88.project2.material.kernel.MaterialFailure;

import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;

/** Maps material domain failures to the shared error envelope without leaking storage details. */
@RestControllerAdvice(annotations = MaterialApi.class)
@Order(Ordered.HIGHEST_PRECEDENCE)
public class MaterialErrorAdvice {
    @ExceptionHandler(MaterialFailure.class)
    ResponseEntity<ApiErrorAdvice.ErrorBody> materialFailure(MaterialFailure failure, WebRequest request) {
        HttpStatus status = HttpStatus.resolve(failure.statusCode());
        if (status == null) {
            status = HttpStatus.INTERNAL_SERVER_ERROR;
        }
        return ResponseEntity.status(status).body(new ApiErrorAdvice.ErrorBody(failure.code(),
                failure.getMessage(), null, ApiErrorAdvice.traceId(request)));
    }

    @ExceptionHandler(org.springframework.dao.DataAccessException.class)
    ResponseEntity<ApiErrorAdvice.ErrorBody> dataAccess(WebRequest request) {
        LoggerFactory.getLogger(MaterialErrorAdvice.class).error("Material persistence failed");
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(new ApiErrorAdvice.ErrorBody(
                "DEPENDENCY_UNAVAILABLE", "The request is temporarily unavailable.", null,
                ApiErrorAdvice.traceId(request)));
    }
}
