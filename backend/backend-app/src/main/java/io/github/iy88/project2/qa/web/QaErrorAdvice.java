package io.github.iy88.project2.qa.web;

import io.github.iy88.project2.http.ApiErrorAdvice;
import io.github.iy88.project2.http.RequestCorrelation;
import io.github.iy88.project2.qa.QaArchivedFailure;
import io.github.iy88.project2.qa.QaFailure;
import io.github.iy88.project2.qa.attachment.QaAttachmentFailure;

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

import java.util.List;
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

    @ExceptionHandler(QaAttachmentFailure.class)
    ResponseEntity<ApiErrorAdvice.ErrorBody> attachment(QaAttachmentFailure failure, WebRequest request) {
        HttpStatus status = HttpStatus.resolve(failure.statusCode());
        if (status == null) {
            status = HttpStatus.INTERNAL_SERVER_ERROR;
        }
        return ResponseEntity.status(status).body(new ApiErrorAdvice.ErrorBody(failure.code(),
                failure.getMessage(), null, traceId(request)));
    }

    @ExceptionHandler(io.github.iy88.project2.qa.QaGenerationOptions.UnsupportedOptionException.class)
    ResponseEntity<ApiErrorAdvice.ErrorBody> unsupportedOption(
            io.github.iy88.project2.qa.QaGenerationOptions.UnsupportedOptionException failure,
            WebRequest request) {
        return ResponseEntity.status(HttpStatus.UNPROCESSABLE_ENTITY).body(new ApiErrorAdvice.ErrorBody(
                failure.errorCode(), "当前模型不支持所选生成选项，请调整生成选项。",
                Map.of("fields", List.of(failure.field())), traceId(request)));
    }

    @ExceptionHandler(io.github.iy88.project2.qa.QaGenerationOptions.RequestConflictException.class)
    ResponseEntity<ApiErrorAdvice.ErrorBody> requestConflict(
            io.github.iy88.project2.qa.QaGenerationOptions.RequestConflictException failure,
            WebRequest request) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(new ApiErrorAdvice.ErrorBody(
                failure.errorCode(), "请求标识已用于不同的请求内容。", null, traceId(request)));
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
