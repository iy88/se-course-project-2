package io.github.iy88.project2.qa.attachment.web;

import io.github.iy88.project2.http.ApiErrorAdvice;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;

/** Handles persistence failures on attachment and citation endpoints. */
@RestControllerAdvice(annotations = QaAttachmentApi.class)
@Order(Ordered.HIGHEST_PRECEDENCE)
public class QaAttachmentErrorAdvice {
    @ExceptionHandler(DataAccessException.class)
    ResponseEntity<ApiErrorAdvice.ErrorBody> dataAccess(WebRequest request) {
        LoggerFactory.getLogger(QaAttachmentErrorAdvice.class).error("QA attachment persistence failed");
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(new ApiErrorAdvice.ErrorBody(
                "DEPENDENCY_UNAVAILABLE", "The request is temporarily unavailable.", null,
                ApiErrorAdvice.traceId(request)));
    }
}
