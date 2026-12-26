package io.github.iy88.project2.stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.core.security.session.SessionAccess;
import io.github.iy88.project2.http.ApiErrorAdvice;
import io.github.iy88.project2.http.ApiFailure;
import io.github.iy88.project2.http.ApiSecurity;
import io.github.iy88.project2.http.RequestCorrelation;
import io.github.iy88.project2.qa.stream.InMemoryStreamWakeHub;
import io.github.iy88.project2.qa.stream.SseSession;
import io.github.iy88.project2.qa.stream.SseSettings;
import io.github.iy88.project2.qa.stream.SseSubscriptionService;
import io.github.iy88.project2.qa.stream.SseTransport;
import io.github.iy88.project2.qa.stream.StreamException;
import io.lettuce.core.RedisClient;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyEmitter;

class QaStreamControllerTest {
    private static final UUID ACCOUNT_ID =
            UUID.fromString("00000000-0000-4000-8000-000000000301");
    private static final UUID SESSION_ID =
            UUID.fromString("00000000-0000-4000-8000-000000000302");
    private static final String TOKEN = "session-token";

    private final SessionAccess access = mock(SessionAccess.class);
    private final SseSubscriptionService service = mock(SseSubscriptionService.class);
    private final SseSession session = mock(SseSession.class);
    private final RedisClient redis = mock(RedisClient.class);
    private final RedisStreamWakeSubscriber wakeSubscriber =
            new RedisStreamWakeSubscriber(redis, "test", new InMemoryStreamWakeHub());
    private final SseSettings settings = new SseSettings(Duration.ofSeconds(15),
            4096, 20, Duration.ofSeconds(1));
    private final SessionAccess.Identity identity =
            new SessionAccess.Identity(ACCOUNT_ID, AccessLevel.STUDENT);
    private QaStreamController controller;

    @BeforeEach
    void setUp() {
        when(session.isClosed()).thenReturn(true);
        when(session.isTerminated()).thenReturn(true);
        StaticListableBeanFactory beans = new StaticListableBeanFactory();
        beans.addBean("subscriptions", service);
        controller = new QaStreamController(beans.getBeanProvider(SseSubscriptionService.class),
                settings, wakeSubscriber, access);
    }

    @Test
    void anonymousEventStreamRequestReturnsTheJsonUnauthorizedEnvelope() throws Exception {
        var mvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new ApiErrorAdvice())
                .addInterceptors(new ApiSecurity(access))
                .addFilters(new RequestCorrelation())
                .build();

        mvc.perform(get("/api/v1/qa/sessions/{sessionId}/events", SESSION_ID)
                        .accept(MediaType.TEXT_EVENT_STREAM))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.code").value("AUTHENTICATION_REQUIRED"))
                .andExpect(jsonPath("$.traceId").isNotEmpty());
        verifyNoInteractions(service, redis);
    }

    @Test
    void opensSubscriptionAndReturnsUnbufferedSseResponse() {
        openReturnsSession();
        when(access.resolve(TOKEN)).thenReturn(Optional.of(identity));

        ResponseEntity<ResponseBodyEmitter> response =
                controller.events(identity, TOKEN, SESSION_ID, "42", null);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-store");
        assertThat(response.getHeaders().getFirst("X-Accel-Buffering")).isEqualTo("no");
        assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.TEXT_EVENT_STREAM);
        assertThat(response.getBody()).isInstanceOf(ResponseBodyEmitter.class);
        ArgumentCaptor<SseTransport> transport = ArgumentCaptor.forClass(SseTransport.class);
        ArgumentCaptor<BooleanSupplier> authenticated =
                ArgumentCaptor.forClass(BooleanSupplier.class);
        verify(service).open(eq(ACCOUNT_ID), eq(SESSION_ID),
                transport.capture(), authenticated.capture(), eq(false));
        assertThat(transport.getValue()).isInstanceOf(ResponseBodySseTransport.class);
        assertThat(authenticated.getValue().getAsBoolean()).isTrue();
        when(access.resolve(TOKEN)).thenReturn(
                Optional.of(new SessionAccess.Identity(ACCOUNT_ID, AccessLevel.TEACHER)));
        assertThat(authenticated.getValue().getAsBoolean()).isFalse();
        when(access.resolve(TOKEN)).thenReturn(Optional.empty());
        assertThat(authenticated.getValue().getAsBoolean()).isFalse();
        verify(redis).connectPubSub();
    }

    @Test
    void incrementalModeIsExplicitAndRejectsUnknownModes() {
        when(service.open(eq(ACCOUNT_ID), eq(SESSION_ID), any(SseTransport.class),
                any(BooleanSupplier.class), eq(true))).thenReturn(session);
        assertThat(controller.events(identity, TOKEN, SESSION_ID, "42", "incremental").getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertThatThrownBy(() -> controller.events(identity, TOKEN, SESSION_ID, "42", "invalid"))
                .isInstanceOf(ApiFailure.class);
    }

    @Test
    void acceptsMissingZeroAndMaximumDecimalLastEventId() {
        openReturnsSession();

        controller.events(identity, TOKEN, SESSION_ID, null, null);
        controller.events(identity, TOKEN, SESSION_ID, "0", null);
        controller.events(identity, TOKEN, SESSION_ID, Long.toString(Long.MAX_VALUE), null);

        verify(service, times(3)).open(eq(ACCOUNT_ID), eq(SESSION_ID),
                any(SseTransport.class), any(BooleanSupplier.class), eq(false));
    }

    @Test
    void rejectsMalformedLastEventIdBeforeStartingSubscriptionOrWake() {
        for (String invalid : List.of("", " ", "-1", "+1", "1.5", "12a",
                "9223372036854775808")) {
            assertThatThrownBy(() -> controller.events(identity, TOKEN, SESSION_ID, invalid, null))
                    .isInstanceOfSatisfying(ApiFailure.class, failure -> {
                        assertThat(failure.status()).isEqualTo(HttpStatus.BAD_REQUEST);
                        assertThat(failure.code()).isEqualTo("INVALID_REQUEST");
                        assertThat(failure.getMessage()).isEqualTo(
                                "Last-Event-ID must be a non-negative decimal sequence.");
                    });
        }
        verifyNoInteractions(service);
        verifyNoInteractions(redis);
        verifyNoInteractions(access);
    }

    @Test
    void reportsUnavailableWithoutStartingWakeWhenSubscriptionSliceIsMissing() {
        StaticListableBeanFactory beans = new StaticListableBeanFactory();
        QaStreamController withoutService = new QaStreamController(
                beans.getBeanProvider(SseSubscriptionService.class), settings, wakeSubscriber, access);

        assertThatThrownBy(() -> withoutService.events(identity, TOKEN, SESSION_ID, "0", null))
                .isInstanceOfSatisfying(ApiFailure.class, failure -> {
                    assertThat(failure.status()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
                    assertThat(failure.code()).isEqualTo("QA_SSE_UNAVAILABLE");
                    assertThat(failure.getMessage()).isEqualTo("QA stream unavailable.");
                    assertThat(failure.retryAfterSeconds()).isNull();
                });
        verifyNoInteractions(redis);
        verifyNoInteractions(access);
    }

    @Test
    void allowsMissingWakeSubscriber() {
        openReturnsSession();
        StaticListableBeanFactory beans = new StaticListableBeanFactory();
        beans.addBean("subscriptions", service);
        QaStreamController withoutWake = new QaStreamController(
                beans.getBeanProvider(SseSubscriptionService.class), settings, null, access);

        assertThat(withoutWake.events(identity, TOKEN, SESSION_ID, null, null).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        verify(service).open(eq(ACCOUNT_ID), eq(SESSION_ID),
                any(SseTransport.class), any(BooleanSupplier.class), eq(false));
    }

    @Test
    void mapsStreamFailuresToPublishedErrors() {
        assertMappedFailure(StreamException.Code.SUBSCRIPTION_UNAVAILABLE,
                HttpStatus.SERVICE_UNAVAILABLE, "QA_SSE_UNAVAILABLE", null);
        assertMappedFailure(StreamException.Code.ACCESS_DENIED,
                HttpStatus.NOT_FOUND, "NOT_FOUND", null);
        for (StreamException.Code code : List.of(StreamException.Code.INVALID_REQUEST,
                StreamException.Code.STALE_GENERATION, StreamException.Code.BATCH_CONFLICT,
                StreamException.Code.BATCH_GAP, StreamException.Code.TERMINAL_CONFLICT)) {
            assertMappedFailure(code, HttpStatus.BAD_REQUEST, "INVALID_REQUEST", null);
        }
    }

    @Test
    void propagatesUnexpectedSubscriptionFailure() {
        doThrow(new IllegalStateException("unexpected")).when(service).open(eq(ACCOUNT_ID), eq(SESSION_ID), any(SseTransport.class), any(BooleanSupplier.class), eq(false));

        assertThatThrownBy(() -> controller.events(identity, TOKEN, SESSION_ID, null, null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("unexpected");
    }

    @Test
    void producerFailureClosesTheSession() {
        openReturnsSession();
        when(session.isClosed()).thenReturn(false);
        doThrow(new IllegalStateException("pump failed")).when(session).pump();

        controller.events(identity, TOKEN, SESSION_ID, null, null);

        verify(session, timeout(2_000)).close();
    }

    @Test
    void writerFailureClosesTheSession() {
        openReturnsSession();
        when(session.isTerminated()).thenReturn(false);
        doThrow(new IllegalStateException("drain failed")).when(session).drain();

        controller.events(identity, TOKEN, SESSION_ID, null, null);

        verify(session, timeout(2_000)).close();
    }

    private void openReturnsSession() {
        when(service.open(eq(ACCOUNT_ID), eq(SESSION_ID),
                any(SseTransport.class), any(BooleanSupplier.class), eq(false))).thenReturn(session);
    }

    private void assertMappedFailure(StreamException.Code code, HttpStatus status,
            String errorCode, Long retryAfterSeconds) {
        doThrow(new StreamException(code, "synthetic failure")).when(service).open(
                eq(ACCOUNT_ID), eq(SESSION_ID), any(SseTransport.class),
                any(BooleanSupplier.class), eq(false));

        assertThatThrownBy(() -> controller.events(identity, TOKEN, SESSION_ID, null, null))
                .isInstanceOfSatisfying(ApiFailure.class, failure -> {
                    assertThat(failure.status()).isEqualTo(status);
                    assertThat(failure.code()).isEqualTo(errorCode);
                    assertThat(failure.getMessage()).isNotBlank();
                    assertThat(failure.retryAfterSeconds()).isEqualTo(retryAfterSeconds);
                });
    }
}
