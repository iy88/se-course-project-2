package io.github.iy88.project2.http;

import io.github.iy88.project2.core.security.session.SessionAccess;

import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

@RestControllerAdvice
public class ApiErrorAdvice extends ResponseEntityExceptionHandler {
    @ExceptionHandler(ApiFailure.class)
    ResponseEntity<ErrorBody> apiFailure(ApiFailure failure, WebRequest request) {
        // A disconnected SSE response cannot be rewritten as JSON on async redispatch.
        if (committed(request)) {
            return null;
        }
        // An error before an SSE handshake still uses the JSON API error envelope.
        var response = ResponseEntity.status(failure.status()).contentType(MediaType.APPLICATION_JSON);
        if (failure.retryAfterSeconds() != null) {
            response.header(HttpHeaders.RETRY_AFTER, Long.toString(failure.retryAfterSeconds()));
        }
        return response.body(new ErrorBody(failure.code(), failure.getMessage(), failure.details(),
                traceId(request)));
    }

    @ExceptionHandler(RateLimited.class)
    ResponseEntity<ErrorBody> rateLimited(RateLimited failure, WebRequest request) {
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .header(HttpHeaders.RETRY_AFTER, Long.toString(failure.retryAfter()))
                .body(new ErrorBody(failure.code(), "Too many attempts. Try again later.",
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
        if (committed(request)) {
            LoggerFactory.getLogger(ApiErrorAdvice.class).debug("Response already committed ({})",
                    failure.getClass().getSimpleName());
            return null;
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

    private static boolean committed(WebRequest request) {
        if (request instanceof ServletWebRequest servlet) {
            HttpServletResponse response = servlet.getResponse();
            return response != null && response.isCommitted();
        }
        return false;
    }

    public static String traceId(WebRequest request) {
        return (String) request.getAttribute(RequestCorrelation.ATTRIBUTE, RequestAttributes.SCOPE_REQUEST);
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ErrorBody(String code, String message, Object details, String traceId) { }
}
