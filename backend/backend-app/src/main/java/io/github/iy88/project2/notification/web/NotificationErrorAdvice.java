package io.github.iy88.project2.notification.web;

import io.github.iy88.project2.http.ApiErrorAdvice;
import io.github.iy88.project2.http.RequestCorrelation;
import io.github.iy88.project2.notification.NotificationFailure;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.TransactionException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.WebRequest;

/** Maps notification failures onto the shared error envelope without exposing storage details. */
@RestControllerAdvice(assignableTypes = NotificationController.class)
@Order(Ordered.HIGHEST_PRECEDENCE)
class NotificationErrorAdvice {
    @ExceptionHandler(NotificationFailure.class)
    ResponseEntity<ApiErrorAdvice.ErrorBody> business(NotificationFailure failure, WebRequest request) {
        return ResponseEntity.status(failure.status()).body(new ApiErrorAdvice.ErrorBody(failure.code(),
                failure.getMessage(), null, traceId(request)));
    }

    @ExceptionHandler({DataAccessException.class, TransactionException.class,
            jakarta.persistence.PersistenceException.class})
    ResponseEntity<ApiErrorAdvice.ErrorBody> unavailable(WebRequest request) {
        NotificationFailure failure = NotificationFailure.unavailable();
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(new ApiErrorAdvice.ErrorBody(
                failure.code(), failure.getMessage(), null, traceId(request)));
    }

    private static String traceId(WebRequest request) {
        return (String) request.getAttribute(RequestCorrelation.ATTRIBUTE, RequestAttributes.SCOPE_REQUEST);
    }
}
