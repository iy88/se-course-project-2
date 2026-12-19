package io.github.iy88.project2.feedback.web;

import io.github.iy88.project2.feedback.FeedbackFailure;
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
@RestControllerAdvice(assignableTypes = FeedbackController.class)
public class FeedbackErrorAdvice {
    @ExceptionHandler(FeedbackFailure.class)
    ResponseEntity<ApiErrorAdvice.ErrorBody> business(FeedbackFailure failure, WebRequest request) {
        return error(failure, request);
    }

    @ExceptionHandler({DataAccessException.class, TransactionException.class})
    ResponseEntity<ApiErrorAdvice.ErrorBody> database(WebRequest request) {
        return error(new FeedbackFailure(503, "FEEDBACK_UNAVAILABLE", "暂时无法处理反馈请求，请稍后重试。"), request);
    }

    private static ResponseEntity<ApiErrorAdvice.ErrorBody> error(FeedbackFailure failure, WebRequest request) {
        String traceId = (String) request.getAttribute(RequestCorrelation.ATTRIBUTE, RequestAttributes.SCOPE_REQUEST);
        return ResponseEntity.status(failure.status()).body(new ApiErrorAdvice.ErrorBody(failure.code(),
                failure.getMessage(), failure.details().isEmpty() ? null : failure.details(), traceId));
    }
}
