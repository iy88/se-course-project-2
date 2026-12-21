package io.github.iy88.project2.qa.attachment.web;

import io.github.iy88.project2.http.ApiErrorAdvice;
import io.github.iy88.project2.qa.attachment.QaAttachmentFailure;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;

/** Maps attachment-domain failures raised through QA session and citation ports globally. */
@RestControllerAdvice
@Order(Ordered.LOWEST_PRECEDENCE)
public class QaAttachmentDomainAdvice {
    @ExceptionHandler(QaAttachmentFailure.class)
    ResponseEntity<ApiErrorAdvice.ErrorBody> attachmentFailure(QaAttachmentFailure failure, WebRequest request) {
        HttpStatus status = HttpStatus.resolve(failure.statusCode());
        if (status == null) {
            status = HttpStatus.INTERNAL_SERVER_ERROR;
        }
        return ResponseEntity.status(status).body(new ApiErrorAdvice.ErrorBody(failure.code(),
                failure.getMessage(), null, ApiErrorAdvice.traceId(request)));
    }
}
