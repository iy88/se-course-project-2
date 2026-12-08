package io.github.iy88.project2.account.support;

import io.github.iy88.project2.account.kernel.AccountLifecycleFailure;
import io.github.iy88.project2.http.ApiErrorAdvice;
import io.github.iy88.project2.http.RequestCorrelation;

import org.springframework.core.annotation.Order;
import org.springframework.dao.DataAccessException;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.TransactionException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.WebRequest;

@Order(-1)
@RestControllerAdvice(annotations = AccountLifecycleApi.class)
public class AccountLifecycleErrorAdvice {
    @ExceptionHandler(AccountLifecycleFailure.class)
    ResponseEntity<ApiErrorAdvice.ErrorBody> business(AccountLifecycleFailure failure, WebRequest request) {
        return error(failure, request);
    }

    @ExceptionHandler({DataAccessException.class, TransactionException.class})
    ResponseEntity<ApiErrorAdvice.ErrorBody> database(WebRequest request) {
        return error(AccountLifecycleFailure.unavailable(), request);
    }

    private static ResponseEntity<ApiErrorAdvice.ErrorBody> error(AccountLifecycleFailure failure, WebRequest request) {
        var traceId = (String) request.getAttribute(RequestCorrelation.ATTRIBUTE, RequestAttributes.SCOPE_REQUEST);
        return ResponseEntity.status(failure.statusCode()).body(new ApiErrorAdvice.ErrorBody(failure.code(),
                failure.getMessage(), failure.details().isEmpty() ? null : failure.details(), traceId));
    }
}
