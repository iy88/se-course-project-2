package io.github.iy88.project2.stream;

import io.github.iy88.project2.core.security.session.SessionAccess;
import io.github.iy88.project2.http.ApiAccess;
import io.github.iy88.project2.http.ApiFailure;
import io.github.iy88.project2.qa.stream.SseSession;
import io.github.iy88.project2.qa.stream.SseSettings;
import io.github.iy88.project2.qa.stream.SseSubscriptionService;
import io.github.iy88.project2.qa.stream.StreamException;

import java.time.Duration;
import java.util.UUID;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyEmitter;

/** QA-03 authenticated session SSE endpoint with snapshot recovery and bounded delivery. */
@RestController
@ConditionalOnProperty(name = "APP_ROLE", havingValue = "api")
@ApiAccess(ApiAccess.Mode.SESSION)
@RequestMapping("/api/v1")
public class QaStreamController {
    private static final String LAST_EVENT_ID = "Last-Event-ID";

    private final org.springframework.beans.factory.ObjectProvider<SseSubscriptionService> subscriptions;
    private final SessionAccess access;
    private final SseSettings settings;
    private final RedisStreamWakeSubscriber wakeSubscriber;

    public QaStreamController(org.springframework.beans.factory.ObjectProvider<SseSubscriptionService> subscriptions, SseSettings settings,
            RedisStreamWakeSubscriber wakeSubscriber, SessionAccess access) {
        this.access = access;
        this.subscriptions = subscriptions;
        this.settings = settings;
        this.wakeSubscriber = wakeSubscriber;
    }

    @GetMapping(value = "/qa/sessions/{sessionId}/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    ResponseEntity<ResponseBodyEmitter> events(
            @RequestAttribute(ApiAccess.IDENTITY) SessionAccess.Identity identity,
            @org.springframework.web.bind.annotation.CookieValue(SessionAccess.SESSION_COOKIE) String token,
            @PathVariable UUID sessionId,
            @RequestHeader(value = LAST_EVENT_ID, required = false) String lastEventId,
            @RequestHeader(value = "X-QA-Stream-Mode", required = false) String streamMode) {
        validateLastEventId(lastEventId);
        if (streamMode != null && !"incremental".equals(streamMode)) {
            throw new ApiFailure(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "Invalid QA stream mode.");
        }
        var service = subscriptions.getIfAvailable();
        if (service == null) {
            throw new ApiFailure(HttpStatus.SERVICE_UNAVAILABLE, "QA_SSE_UNAVAILABLE", "QA stream unavailable.");
        }
        if (wakeSubscriber != null) {
            wakeSubscriber.ensureStarted();
        }
        ResponseBodyEmitter emitter = new ResponseBodyEmitter(0L);
        ResponseBodySseTransport transport = new ResponseBodySseTransport(emitter);
        SseSession session;
        try {
            session = service.open(identity.accountId(), sessionId, transport,
                    () -> access.resolve(token).filter(identity::equals).isPresent(), streamMode != null);
        } catch (StreamException failure) {
            throw failure(failure);
        }
        emitter.onCompletion(session::close);
        emitter.onTimeout(() -> {
            session.close();
            transport.complete();
        });
        emitter.onError(failure -> session.close());
        Duration wait = settings.fallbackCatchupInterval().compareTo(settings.heartbeat()) < 0
                ? settings.fallbackCatchupInterval() : settings.heartbeat();
        Thread.ofVirtual().name("qa-sse-producer-" + sessionId).start(() -> producer(session, wait));
        Thread.ofVirtual().name("qa-sse-writer-" + sessionId).start(() -> writer(session, transport));
        return ResponseEntity.ok()
                .cacheControl(org.springframework.http.CacheControl.noStore())
                .header("X-Accel-Buffering", "no")
                .contentType(MediaType.TEXT_EVENT_STREAM)
                .body(emitter);
    }

    private static void producer(SseSession session, Duration wait) {
        try {
            while (!session.isClosed()) {
                session.pump();
                if (!session.isClosed()) {
                    session.awaitActivity(wait);
                }
            }
        } catch (RuntimeException failure) {
            session.close();
        }
    }

    private static void writer(SseSession session, ResponseBodySseTransport transport) {
        try {
            while (!session.isTerminated()) {
                session.drain();
                if (!session.isTerminated()) {
                    session.awaitWriter(Duration.ofMillis(500));
                }
            }
        } catch (RuntimeException failure) {
            session.close();
            transport.completeWithError(failure);
        }
    }

    private static void validateLastEventId(String lastEventId) {
        if (lastEventId == null) {
            return;
        }
        if (lastEventId.isBlank() || !lastEventId.chars().allMatch(Character::isDigit)) {
            throw new ApiFailure(HttpStatus.BAD_REQUEST, "INVALID_REQUEST",
                    "Last-Event-ID must be a non-negative decimal sequence.");
        }
        try {
            Long.parseLong(lastEventId);
        } catch (NumberFormatException failure) {
            throw new ApiFailure(HttpStatus.BAD_REQUEST, "INVALID_REQUEST",
                    "Last-Event-ID must be a non-negative decimal sequence.");
        }
    }

    private static ApiFailure failure(StreamException failure) {
        return switch (failure.code()) {
            case SUBSCRIPTION_UNAVAILABLE -> new ApiFailure(HttpStatus.SERVICE_UNAVAILABLE,
                    "QA_SSE_UNAVAILABLE", "QA stream is temporarily unavailable.");
            case ACCESS_DENIED -> new ApiFailure(HttpStatus.NOT_FOUND, "NOT_FOUND",
                    "Session not found.");
            default -> new ApiFailure(HttpStatus.BAD_REQUEST, "INVALID_REQUEST",
                    "Invalid QA stream request.");
        };
    }
}
