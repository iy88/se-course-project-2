package io.github.iy88.project2.qa.web;

import io.github.iy88.project2.http.ApiErrorAdvice;
import io.github.iy88.project2.http.RequestCorrelation;
import io.github.iy88.project2.qa.QaArchivedFailure;
import io.github.iy88.project2.qa.QaFailure;

import org.springframework.core.annotation.Order;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.TransactionException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.WebRequest;

import java.util.Map;

@Order(-1)
@RestControllerAdvice(basePackages = "io.github.iy88.project2.qa")
public class QaErrorAdvice {
    @ExceptionHandler(QaArchivedFailure.class)
    ResponseEntity<ApiErrorAdvice.ErrorBody> archived(QaArchivedFailure failure, WebRequest request) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(new ApiErrorAdvice.ErrorBody(
                "SESSION_ARCHIVED", failure.getMessage(),
                Map.of("snapshot", failure.snapshot()), traceId(request)));
    }

    @ExceptionHandler(QaFailure.class)
    ResponseEntity<ApiErrorAdvice.ErrorBody> business(QaFailure failure, WebRequest request) {
        var response = ResponseEntity.status(failure.status());
        if (failure.retryAfterSeconds() != null) {
            response.header(HttpHeaders.RETRY_AFTER, Long.toString(failure.retryAfterSeconds()));
        }
        return response.body(new ApiErrorAdvice.ErrorBody(failure.code(), failure.getMessage(),
                failure.details().isEmpty() ? null : failure.details(), traceId(request)));
    }

    @ExceptionHandler({DataAccessException.class, TransactionException.class})
    ResponseEntity<ApiErrorAdvice.ErrorBody> database(WebRequest request) {
        return business(QaFailure.unavailable(), request);
    }

    private static String traceId(WebRequest request) {
        return (String) request.getAttribute(RequestCorrelation.ATTRIBUTE,
                RequestAttributes.SCOPE_REQUEST);
    }
}
