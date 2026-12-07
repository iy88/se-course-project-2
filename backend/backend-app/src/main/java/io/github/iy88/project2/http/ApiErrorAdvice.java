package io.github.iy88.project2.http;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.github.iy88.project2.core.security.SessionAccess;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

@RestControllerAdvice
class ApiErrorAdvice extends ResponseEntityExceptionHandler {
    @ExceptionHandler(ApiFailure.class)
    ResponseEntity<ErrorBody> apiFailure(ApiFailure failure, WebRequest request) {
        return ResponseEntity.status(failure.status())
                .body(new ErrorBody(failure.code(), failure.getMessage(), failure.details(), traceId(request)));
    }

    @ExceptionHandler(AccountRateLimited.class)
    ResponseEntity<ErrorBody> rateLimited(AccountRateLimited failure, WebRequest request) {
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .header(HttpHeaders.RETRY_AFTER, Long.toString(failure.retryAfter()))
                .body(new ErrorBody("ACCOUNT_ENTRY_RATE_LIMITED", "Too many attempts. Try again later.",
                        null, traceId(request)));
    }

    @ExceptionHandler(SessionAccess.Unavailable.class)
    ResponseEntity<ErrorBody> unavailable(WebRequest request) {
        return apiFailure(new ApiFailure(HttpStatus.SERVICE_UNAVAILABLE, "AUTHENTICATION_UNAVAILABLE",
                "Authentication is temporarily unavailable."), request);
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<ErrorBody> internalError(Exception failure, WebRequest request) throws Exception {
        if (traceId(request) == null) {
            throw failure;
        }
        LoggerFactory.getLogger(ApiErrorAdvice.class).error("API request failed ({})",
                failure.getClass().getSimpleName());
        return apiFailure(new ApiFailure(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR",
                "The request could not be completed."), request);
    }

    @Override
    protected ResponseEntity<Object> handleExceptionInternal(Exception failure, Object body, HttpHeaders headers,
            HttpStatusCode status, WebRequest request) {
        String id = traceId(request);
        HttpStatus known = HttpStatus.resolve(status.value());
        if (id == null || known == null) {
            return super.handleExceptionInternal(failure, body, headers, status, request);
        }
        String code = known == HttpStatus.BAD_REQUEST ? "INVALID_REQUEST" : known.name();
        var error = new ErrorBody(code, known.getReasonPhrase(), null, id);
        return super.handleExceptionInternal(failure, error, headers, status, request);
    }

    private static String traceId(WebRequest request) {
        return (String) request.getAttribute(RequestCorrelation.ATTRIBUTE, RequestAttributes.SCOPE_REQUEST);
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record ErrorBody(String code, String message, Object details, String traceId) { }
}
