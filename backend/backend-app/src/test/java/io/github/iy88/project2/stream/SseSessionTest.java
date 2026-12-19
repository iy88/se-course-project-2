package io.github.iy88.project2.stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.QaViews;
import io.github.iy88.project2.qa.stream.InMemoryStreamWakeHub;
import io.github.iy88.project2.qa.stream.SseConnectionLease;
import io.github.iy88.project2.qa.stream.SseFrame;
import io.github.iy88.project2.qa.stream.SseSession;
import io.github.iy88.project2.qa.stream.SseSettings;
import io.github.iy88.project2.qa.stream.SseSubscriptionService;
import io.github.iy88.project2.qa.stream.SseTransport;
import io.github.iy88.project2.qa.stream.StreamEvent;
import io.github.iy88.project2.qa.stream.StreamEvents;
import io.github.iy88.project2.qa.stream.StreamException;
import io.github.iy88.project2.qa.stream.StreamPayloadCodec;
import io.github.iy88.project2.qa.stream.StreamReader;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class SseSessionTest {
    private final UUID actorId = UUID.randomUUID();
    private final UUID sessionId = UUID.randomUUID();
    private final MutableClock clock = new MutableClock(Instant.parse("2026-12-19T00:00:00Z"));
    private final StreamPayloadCodec codec = new StreamPayloadCodec();
    private final InMemoryStreamWakeHub hub = new InMemoryStreamWakeHub();
    private QaPorts.QaReadPort reads;
    private StreamReader stream;
    private SseConnectionLease leases;
    private RecordingTransport transport;
    private SseSubscriptionService service;
    private SseSettings settings;

    @BeforeEach
    void setUp() {
        reads = mock(QaPorts.QaReadPort.class);
        stream = mock(StreamReader.class);
        leases = mock(SseConnectionLease.class);
        transport = new RecordingTransport();
        settings = new SseSettings(Duration.ofSeconds(15), Duration.ofSeconds(60), 4, 4096, 10,
                Duration.ofSeconds(1));
        when(reads.readOwnedSnapshot(actorId, sessionId, null)).thenReturn(snapshot("5"));
        when(reads.authorizeSubscription(org.mockito.ArgumentMatchers.eq(actorId),
                org.mockito.ArgumentMatchers.eq(sessionId), any())).thenReturn(stamp(2));
        when(leases.acquire(org.mockito.ArgumentMatchers.eq(actorId), any(), anyInt()))
                .thenReturn(Optional.of("token-1"));
        when(leases.renew(org.mockito.ArgumentMatchers.eq(actorId),
                org.mockito.ArgumentMatchers.eq("token-1"), any())).thenReturn(true);
        when(stream.readAfter(sessionId, 5, 10, 2)).thenReturn(StreamReader.Result.of(List.of()));
        service = new SseSubscriptionService(reads, stream, hub, leases, codec, settings, clock);
    }

    @Test
    void sendsSnapshotThenOrderedBusinessEventsAndHeartbeatComments() {
        SseSession session = service.open(actorId, actorId, sessionId, transport, () -> true);
        StreamEvent delta = new StreamEvent(6, StreamEvents.DELTA, UUID.randomUUID(),
                "{\"answerVersionId\":\"a\",\"partId\":\"p\",\"kind\":\"GENERAL\","
                        + "\"markdownAppend\":\"文本\",\"citationIds\":[]}", clock.instant());
        when(stream.readAfter(sessionId, 5, 10, 2)).thenReturn(StreamReader.Result.of(List.of(delta)));
        session.pump();
        session.drain();

        assertThat(transport.frames).extracting(SseFrame::event)
                .containsExactly(StreamEvents.SNAPSHOT, StreamEvents.DELTA);
        assertThat(transport.frames.getFirst().id()).isEqualTo("5");
        assertThat(transport.frames.get(1).id()).isEqualTo("6");
        assertThat(transport.frames.get(1).encode()).contains("id: 6\nevent: delta\n")
                .contains("data: {").endsWith("\n\n");

        clock.advance(Duration.ofSeconds(16));
        session.drain();
        assertThat(transport.frames.getLast().encode()).isEqualTo(":heartbeat\n\n");
        assertThat(transport.frames.getLast().carriesPrivateData()).isFalse();

        session.close();
        verify(leases).release(actorId, "token-1");
    }

    @Test
    void revokedAccessClearsQueuedPrivateEventsAndClosesWithoutSequence() {
        SseSession session = service.open(actorId, actorId, sessionId, transport, () -> true);
        session.drain();
        assertThat(transport.frames).hasSize(1);
        StreamEvent delta = new StreamEvent(6, StreamEvents.DELTA, UUID.randomUUID(), "{}",
                clock.instant());
        when(stream.readAfter(sessionId, 5, 10, 2)).thenReturn(StreamReader.Result.of(List.of(delta)));
        session.pump();
        when(reads.authorizeSubscription(org.mockito.ArgumentMatchers.eq(actorId),
                org.mockito.ArgumentMatchers.eq(sessionId), any())).thenReturn(stamp(3));
        session.drain();

        assertThat(transport.frames).extracting(SseFrame::event)
                .containsExactly(StreamEvents.SNAPSHOT, StreamEvents.SUBSCRIPTION_CLOSED);
        SseFrame closed = transport.frames.getLast();
        assertThat(closed.id()).isNull();
        assertThat(closed.data()).isEqualTo("{}");
        assertThat(closed.carriesPrivateData()).isFalse();
        assertThat(session.isClosed()).isTrue();
        assertThat(transport.completed).isTrue();
        verify(leases).release(actorId, "token-1");
    }

    @Test
    void leaseRenewalFailureStopsPrivateDeliveryAndCloses() {
        SseSession session = service.open(actorId, actorId, sessionId, transport, () -> true);
        session.drain();
        StreamEvent delta = new StreamEvent(6, StreamEvents.DELTA, UUID.randomUUID(), "{}",
                clock.instant());
        when(stream.readAfter(sessionId, 5, 10, 2)).thenReturn(StreamReader.Result.of(List.of(delta)));
        session.pump();
        when(leases.renew(org.mockito.ArgumentMatchers.eq(actorId),
                org.mockito.ArgumentMatchers.eq("token-1"), any())).thenThrow(
                        new StreamException(StreamException.Code.LEASE_UNAVAILABLE, "down"));
        session.drain();

        assertThat(transport.frames).extracting(SseFrame::event)
                .containsExactly(StreamEvents.SNAPSHOT, StreamEvents.SUBSCRIPTION_CLOSED);
        assertThat(transport.frames.get(1).carriesPrivateData()).isFalse();
        assertThat(session.isClosed()).isTrue();
    }

    @Test
    void slowClientQueueBoundDiscardsPendingDataAndCloses() {
        SseSettings small = new SseSettings(Duration.ofSeconds(15), Duration.ofSeconds(60), 4, 300, 10,
                Duration.ofSeconds(1));
        service = new SseSubscriptionService(reads, stream, hub, leases, codec, small, clock);
        SseSession session = service.open(actorId, actorId, sessionId, transport, () -> true);
        session.drain();
        String large = "x".repeat(220);
        StreamEvent first = new StreamEvent(6, StreamEvents.DELTA, UUID.randomUUID(),
                "{\"markdownAppend\":\"" + large + "\"}", clock.instant());
        StreamEvent second = new StreamEvent(7, StreamEvents.DELTA, UUID.randomUUID(),
                "{\"markdownAppend\":\"" + large + "\"}", clock.instant());
        when(stream.readAfter(sessionId, 5, 10, 2)).thenReturn(StreamReader.Result.of(List.of(first, second)));
        session.pump();
        session.drain();

        assertThat(transport.frames).extracting(SseFrame::event)
                .containsExactly(StreamEvents.SNAPSHOT, StreamEvents.SUBSCRIPTION_CLOSED);
        assertThat(session.isClosed()).isTrue();
        verify(leases).release(actorId, "token-1");
    }

    @Test
    void gapReplacesPendingBufferWithFreshSnapshotReplacement() {
        when(reads.readOwnedSnapshot(actorId, sessionId, null)).thenReturn(snapshot("5"), snapshot("9"));
        SseSession session = service.open(actorId, actorId, sessionId, transport, () -> true);
        session.drain();
        StreamEvent delta = new StreamEvent(6, StreamEvents.DELTA, UUID.randomUUID(), "{}",
                clock.instant());
        when(stream.readAfter(sessionId, 5, 10, 2)).thenReturn(StreamReader.Result.of(List.of(delta)));
        session.pump();
        when(stream.readAfter(sessionId, 6, 10, 2)).thenReturn(StreamReader.Result.gapFound());
        hub.signal(sessionId, 8);
        session.pump();
        session.drain();

        assertThat(transport.frames).extracting(SseFrame::event)
                .containsExactly(StreamEvents.SNAPSHOT, StreamEvents.SNAPSHOT);
        assertThat(transport.frames.get(1).id()).isEqualTo("9");
        assertThat(transport.frames.get(1).data()).contains("\"throughSeq\":\"9\"");
    }

    @Test
    void enforcesAccountConnectionLimitAndOwnershipBeforeLease() {
        when(leases.acquire(actorId, Duration.ofSeconds(60), 4)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.open(actorId, actorId, sessionId, transport, () -> true))
                .isInstanceOfSatisfying(StreamException.class,
                        failure -> assertThat(failure.code())
                                .isEqualTo(StreamException.Code.CONNECTION_LIMITED));

        when(reads.authorizeSubscription(org.mockito.ArgumentMatchers.eq(actorId),
                org.mockito.ArgumentMatchers.eq(sessionId), any()))
                .thenReturn(new QaPorts.AccessStamp(UUID.randomUUID(), 2, 1));
        assertThatThrownBy(() -> service.open(actorId, actorId, sessionId, transport, () -> true))
                .isInstanceOfSatisfying(StreamException.class,
                        failure -> assertThat(failure.code())
                                .isEqualTo(StreamException.Code.ACCESS_DENIED));
        verify(leases, never()).release(any(), any());
    }

    @Test
    void revokedLoginDiscardsQueuedSnapshotBeforeFirstWrite() {
        var valid = new java.util.concurrent.atomic.AtomicBoolean(true);
        var session = service.open(actorId, actorId, sessionId, transport, valid::get);
        valid.set(false);
        session.drain();
        assertThat(transport.frames).extracting(SseFrame::event).containsExactly(StreamEvents.SUBSCRIPTION_CLOSED);
    }

    @Test
    void transportFailureClearsPendingAndCompletesWithError() {
        RuntimeException failure = new IllegalStateException("socket closed");
        transport.sendFailure = failure;
        SseSession session = service.open(actorId, actorId, sessionId, transport, () -> true);
        session.drain();

        assertThat(transport.error).isSameAs(failure);
        assertThat(transport.completed).isTrue();
        assertThat(session.isClosed()).isTrue();
    }

    private QaViews.SessionSnapshot snapshot(String throughSeq) {
        return new QaViews.SessionSnapshot(sessionId, null, "1", throughSeq, null, null, null, null,
                List.of(), List.of(), QaViews.ContextUsage.unavailable(), List.of());
    }

    private QaPorts.AccessStamp stamp(long deleteRevision) {
        return new QaPorts.AccessStamp(actorId, deleteRevision, 1);
    }

    private static final class RecordingTransport implements SseTransport {
        final List<SseFrame> frames = new ArrayList<>();
        boolean completed;
        Throwable error;
        RuntimeException sendFailure;

        @Override
        public void send(SseFrame frame) {
            if (sendFailure != null) {
                throw sendFailure;
            }
            frames.add(frame);
        }

        @Override
        public void complete() {
            completed = true;
        }

        @Override
        public void completeWithError(Throwable failure) {
            error = failure;
            completed = true;
        }
    }

    private static final class MutableClock extends Clock {
        private Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
