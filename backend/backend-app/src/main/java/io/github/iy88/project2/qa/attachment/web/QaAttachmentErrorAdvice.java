package io.github.iy88.project2.qa.attachment.web;

import io.github.iy88.project2.http.ApiErrorAdvice;
import io.github.iy88.project2.qa.attachment.QaAttachmentFailure;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;

/** Maps temporary attachment failures to the shared error envelope without storage details. */
@RestControllerAdvice(annotations = QaAttachmentApi.class)
@Order(Ordered.HIGHEST_PRECEDENCE)
public class QaAttachmentErrorAdvice {
    @ExceptionHandler(QaAttachmentFailure.class)
    ResponseEntity<ApiErrorAdvice.ErrorBody> attachmentFailure(QaAttachmentFailure failure, WebRequest request) {
        HttpStatus status = HttpStatus.resolve(failure.statusCode());
        if (status == null) {
            status = HttpStatus.INTERNAL_SERVER_ERROR;
        }
        return ResponseEntity.status(status).body(new ApiErrorAdvice.ErrorBody(failure.code(),
                failure.getMessage(), null, ApiErrorAdvice.traceId(request)));
    }

    @ExceptionHandler(DataAccessException.class)
    ResponseEntity<ApiErrorAdvice.ErrorBody> dataAccess(WebRequest request) {
        LoggerFactory.getLogger(QaAttachmentErrorAdvice.class).error("QA attachment persistence failed");
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(new ApiErrorAdvice.ErrorBody(
                "DEPENDENCY_UNAVAILABLE", "The request is temporarily unavailable.", null,
                ApiErrorAdvice.traceId(request)));
    }
}
