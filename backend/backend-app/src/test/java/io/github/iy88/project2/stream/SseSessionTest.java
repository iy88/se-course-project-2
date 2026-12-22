package io.github.iy88.project2.stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.qa.QaFailure;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.QaViews;
import io.github.iy88.project2.qa.stream.InMemoryStreamWakeHub;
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
    private final UUID instanceId = UUID.randomUUID();
    private final MutableClock clock = new MutableClock(Instant.parse("2026-12-19T00:00:00Z"));
    private final StreamPayloadCodec codec = new StreamPayloadCodec();
    private final InMemoryStreamWakeHub hub = new InMemoryStreamWakeHub();
    private QaPorts.QaReadPort reads;
    private StreamReader stream;
    private QaPorts.StreamLeasePort leases;
    private QaPorts.StreamLease userLease;
    private QaPorts.StreamLease sessionLease;
    private QaPorts.StreamLease instanceLease;
    private RecordingTransport transport;
    private SseSubscriptionService service;
    private SseSettings settings;

    @BeforeEach
    void setUp() {
        reads = mock(QaPorts.QaReadPort.class);
        stream = mock(StreamReader.class);
        leases = mock(QaPorts.StreamLeasePort.class);
        transport = new RecordingTransport();
        settings = new SseSettings(Duration.ofSeconds(15), Duration.ofSeconds(60), 4, 4096, 10,
                Duration.ofSeconds(1));
        userLease = lease(QaPorts.StreamLeaseKind.USER, actorId, "user-token");
        sessionLease = lease(QaPorts.StreamLeaseKind.SESSION, sessionId, "session-token");
        instanceLease = lease(QaPorts.StreamLeaseKind.INSTANCE, instanceId, "instance-token");
        stubScopedLeases(leases, actorId, sessionId, instanceId, userLease, sessionLease,
                instanceLease);
        when(reads.readConsistentSnapshot(actorId, sessionId, null))
                .thenReturn(consistent(snapshot("5"), stamp(2)));
        when(reads.authorizeSubscription(org.mockito.ArgumentMatchers.eq(actorId),
                org.mockito.ArgumentMatchers.eq(sessionId), any())).thenReturn(stamp(2));
        when(stream.readAfter(sessionId, 5, 10, 2)).thenReturn(StreamReader.Result.of(List.of()));
        service = new SseSubscriptionService(reads, stream, hub, leases, instanceId, settings, codec,
                clock);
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
        verifyDefaultLeasesReleasedOnce();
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
        verifyDefaultLeasesReleasedOnce();
    }

    @Test
    void leaseRenewalFailureStopsPrivateDeliveryAndCloses() {
        SseSession session = service.open(actorId, actorId, sessionId, transport, () -> true);
        session.drain();
        StreamEvent delta = new StreamEvent(6, StreamEvents.DELTA, UUID.randomUUID(), "{}",
                clock.instant());
        when(stream.readAfter(sessionId, 5, 10, 2)).thenReturn(StreamReader.Result.of(List.of(delta)));
        session.pump();
        when(leases.renewAll(any(), any())).thenThrow(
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
        service = new SseSubscriptionService(reads, stream, hub, leases, instanceId, small, codec,
                clock);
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
        verifyDefaultLeasesReleasedOnce();
    }

    @Test
    void gapReplacesPendingBufferWithFreshSnapshotReplacement() {
        when(reads.readConsistentSnapshot(actorId, sessionId, null))
                .thenReturn(consistent(snapshot("5"), stamp(2)),
                        consistent(snapshot("9"), stamp(2)));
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
        when(leases.acquire(QaPorts.StreamLeaseKind.USER, actorId, Duration.ofSeconds(60), 4))
                .thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.open(actorId, actorId, sessionId, transport, () -> true))
                .isInstanceOfSatisfying(StreamException.class,
                        failure -> assertThat(failure.code())
                                .isEqualTo(StreamException.Code.CONNECTION_LIMITED));

        when(reads.readConsistentSnapshot(actorId, sessionId, null))
                .thenReturn(consistent(snapshot("5"),
                        new QaPorts.AccessStamp(UUID.randomUUID(), 2, 1)));
        assertThatThrownBy(() -> service.open(actorId, actorId, sessionId, transport, () -> true))
                .isInstanceOfSatisfying(StreamException.class,
                        failure -> assertThat(failure.code())
                                .isEqualTo(StreamException.Code.ACCESS_DENIED));
        verify(leases, times(1)).acquire(QaPorts.StreamLeaseKind.USER, actorId,
                Duration.ofSeconds(60), 4);
        verify(leases, times(1)).acquire(any(), any(), any(), anyInt());
        verify(leases, never()).release(any(), any(), any());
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

    @Test
    void heartbeatStartsAtConfiguredIntervalAndDoesNotRepeatWithoutTimeAdvance() {
        SseSession session = service.open(actorId, actorId, sessionId, transport, () -> true);
        session.drain();
        assertThat(transport.frames).hasSize(1);

        clock.advance(Duration.ofSeconds(14));
        session.drain();
        assertThat(transport.frames).hasSize(1);

        clock.advance(Duration.ofSeconds(1));
        session.drain();
        assertThat(transport.frames).hasSize(2);
        SseFrame heartbeat = transport.frames.getLast();
        assertThat(heartbeat.id()).isNull();
        assertThat(heartbeat.event()).isNull();
        assertThat(heartbeat.carriesPrivateData()).isFalse();
        assertThat(heartbeat.encode()).isEqualTo(":heartbeat\n\n");

        session.drain();
        assertThat(transport.frames).hasSize(2);

        clock.advance(Duration.ofSeconds(15));
        session.drain();
        assertThat(transport.frames).hasSize(3);
        assertThat(transport.frames.getLast().encode()).isEqualTo(":heartbeat\n\n");
        session.close();
    }

    @Test
    void businessFrameResetsHeartbeatTimer() {
        StreamEvent delta = new StreamEvent(6, StreamEvents.DELTA, UUID.randomUUID(), "{}",
                clock.instant());
        when(stream.readAfter(sessionId, 5, 10, 2)).thenReturn(StreamReader.Result.of(List.of(delta)));
        SseSession session = service.open(actorId, actorId, sessionId, transport, () -> true);
        clock.advance(Duration.ofSeconds(14));
        session.pump();
        session.drain();
        assertThat(transport.frames).extracting(SseFrame::event)
                .containsExactly(StreamEvents.SNAPSHOT, StreamEvents.DELTA);

        clock.advance(Duration.ofSeconds(1));
        session.drain();
        assertThat(transport.frames).hasSize(2);

        clock.advance(Duration.ofSeconds(14));
        session.drain();
        assertThat(transport.frames).hasSize(3);
        assertThat(transport.frames.getLast().event()).isNull();
        assertThat(transport.frames.getLast().comment()).isEqualTo("heartbeat");
        session.close();
    }

    @Test
    void expiredLeaseRenewalFailureClosesBeforeReadingMoreEvents() {
        SseSession session = service.open(actorId, actorId, sessionId, transport, () -> true);
        session.drain();
        verify(leases).renewAll(defaultLeaseList(), Duration.ofSeconds(60));
        when(leases.renewAll(any(), any())).thenReturn(false);

        clock.advance(Duration.ofSeconds(29));
        session.pump();
        verify(stream).readAfter(sessionId, 5, 10, 2);

        clock.advance(Duration.ofSeconds(1));
        session.pump();
        session.drain();

        assertThat(transport.frames).extracting(SseFrame::event)
                .containsExactly(StreamEvents.SNAPSHOT, StreamEvents.SUBSCRIPTION_CLOSED);
        assertThat(transport.frames.getLast().id()).isNull();
        assertThat(transport.frames.getLast().carriesPrivateData()).isFalse();
        assertThat(session.isClosed()).isTrue();
        assertThat(session.isTerminated()).isTrue();
        assertThat(transport.completed).isTrue();
        assertThat(transport.error).isNull();
        verify(stream, times(1)).readAfter(sessionId, 5, 10, 2);
        verify(leases, times(2)).renewAll(defaultLeaseList(), Duration.ofSeconds(60));
        verifyDefaultLeasesReleasedOnce();
    }

    @Test
    void slowClientQueueBoundaryKeepsFittingFramesAndClosesWhenNextFrameExceedsBudget() {
        StreamEvent first = new StreamEvent(6, StreamEvents.DELTA, UUID.randomUUID(), "{}",
                clock.instant());
        StreamEvent second = new StreamEvent(7, StreamEvents.DELTA, UUID.randomUUID(), "{}",
                clock.instant());
        StreamEvent third = new StreamEvent(8, StreamEvents.DELTA, UUID.randomUUID(), "{}",
                clock.instant());
        int frameBytes = SseFrame.event(first).byteSize();
        SseSettings exactBudget = new SseSettings(Duration.ofSeconds(15), Duration.ofSeconds(60), 4,
                frameBytes, 10, Duration.ofSeconds(1));
        service = new SseSubscriptionService(reads, stream, hub, leases, instanceId, exactBudget,
                codec, clock);
        SseSession session = service.open(actorId, actorId, sessionId, transport, () -> true);
        session.drain();

        when(stream.readAfter(sessionId, 5, 10, 2)).thenReturn(StreamReader.Result.of(List.of(first)));
        session.pump();
        session.drain();
        assertThat(transport.frames).extracting(SseFrame::event)
                .containsExactly(StreamEvents.SNAPSHOT, StreamEvents.DELTA);

        when(stream.readAfter(sessionId, 6, 10, 2))
                .thenReturn(StreamReader.Result.of(List.of(second, third)));
        hub.signal(sessionId, 8);
        session.pump();
        session.drain();

        assertThat(transport.frames).extracting(SseFrame::event)
                .containsExactly(StreamEvents.SNAPSHOT, StreamEvents.DELTA,
                        StreamEvents.SUBSCRIPTION_CLOSED);
        assertThat(transport.frames.get(2).id()).isNull();
        assertThat(session.isClosed()).isTrue();
        assertThat(session.isTerminated()).isTrue();
        assertThat(transport.completed).isTrue();
        verifyDefaultLeasesReleasedOnce();

        int sentFrames = transport.frames.size();
        session.pump();
        session.drain();
        session.close();
        assertThat(transport.frames).hasSize(sentFrames);
        verifyDefaultLeasesReleasedOnce();
    }

    @Test
    void transportFailureDuringDeliveryClearsPendingFramesAndReleasesOnce() {
        SseSession session = service.open(actorId, actorId, sessionId, transport, () -> true);
        session.drain();
        StreamEvent delta = new StreamEvent(6, StreamEvents.DELTA, UUID.randomUUID(), "{}",
                clock.instant());
        StreamEvent next = new StreamEvent(7, StreamEvents.DELTA, UUID.randomUUID(), "{}",
                clock.instant());
        when(stream.readAfter(sessionId, 5, 10, 2))
                .thenReturn(StreamReader.Result.of(List.of(delta, next)));
        session.pump();
        RuntimeException failure = new IllegalStateException("broken pipe");
        transport.sendFailure = failure;
        session.drain();

        assertThat(transport.frames).extracting(SseFrame::event)
                .containsExactly(StreamEvents.SNAPSHOT);
        assertThat(transport.error).isSameAs(failure);
        assertThat(transport.completed).isTrue();
        assertThat(transport.errorCalls).isEqualTo(1);
        assertThat(transport.completeCalls).isEqualTo(0);
        assertThat(session.isClosed()).isTrue();
        assertThat(session.isTerminated()).isTrue();

        session.pump();
        session.drain();
        session.close();
        assertThat(transport.frames).hasSize(1);
        assertThat(transport.errorCalls).isEqualTo(1);
        verifyDefaultLeasesReleasedOnce();
    }

    @Test
    void closeDiscardsPendingFramesAndIgnoresTransportCompletionFailure() {
        SseSession session = service.open(actorId, actorId, sessionId, transport, () -> true);
        session.drain();
        StreamEvent delta = new StreamEvent(6, StreamEvents.DELTA, UUID.randomUUID(), "{}",
                clock.instant());
        when(stream.readAfter(sessionId, 5, 10, 2)).thenReturn(StreamReader.Result.of(List.of(delta)));
        session.pump();
        transport.completeFailure = new IllegalStateException("response already closed");
        session.close();
        session.close();
        session.drain();
        session.drain();

        assertThat(transport.frames).extracting(SseFrame::event)
                .containsExactly(StreamEvents.SNAPSHOT);
        assertThat(transport.completed).isTrue();
        assertThat(transport.error).isNull();
        assertThat(transport.completeCalls).isEqualTo(1);
        assertThat(session.isClosed()).isTrue();
        assertThat(session.isTerminated()).isTrue();
        verifyDefaultLeasesReleasedOnce();
    }

    @Test
    void reconnectAfterTransportFailureAcquiresNewLeaseAndStartsFromFreshSnapshot() {
        var firstUser = lease(QaPorts.StreamLeaseKind.USER, actorId, "user-token-1");
        var firstSession = lease(QaPorts.StreamLeaseKind.SESSION, sessionId, "session-token-1");
        var firstInstance = lease(QaPorts.StreamLeaseKind.INSTANCE, instanceId,
                "instance-token-1");
        var secondUser = lease(QaPorts.StreamLeaseKind.USER, actorId, "user-token-2");
        var secondSession = lease(QaPorts.StreamLeaseKind.SESSION, sessionId, "session-token-2");
        var secondInstance = lease(QaPorts.StreamLeaseKind.INSTANCE, instanceId,
                "instance-token-2");
        when(leases.acquire(QaPorts.StreamLeaseKind.USER, actorId, Duration.ofSeconds(60), 4))
                .thenReturn(Optional.of(firstUser), Optional.of(secondUser));
        when(leases.acquire(QaPorts.StreamLeaseKind.SESSION, sessionId, Duration.ofSeconds(60), 4))
                .thenReturn(Optional.of(firstSession), Optional.of(secondSession));
        when(leases.acquire(QaPorts.StreamLeaseKind.INSTANCE, instanceId, Duration.ofSeconds(60),
                64)).thenReturn(Optional.of(firstInstance), Optional.of(secondInstance));
        when(reads.readConsistentSnapshot(actorId, sessionId, null))
                .thenReturn(consistent(snapshot("5"), stamp(2)),
                        consistent(snapshot("8"), stamp(2)));
        RecordingTransport firstTransport = new RecordingTransport();
        firstTransport.sendFailure = new IllegalStateException("broken pipe");
        SseSession first = service.open(actorId, actorId, sessionId, firstTransport, () -> true);
        first.drain();
        assertThat(first.isClosed()).isTrue();
        assertThat(first.isTerminated()).isTrue();
        verify(leases).release(QaPorts.StreamLeaseKind.USER, actorId, "user-token-1");
        verify(leases).release(QaPorts.StreamLeaseKind.SESSION, sessionId, "session-token-1");
        verify(leases).release(QaPorts.StreamLeaseKind.INSTANCE, instanceId, "instance-token-1");

        StreamEvent event = new StreamEvent(9, StreamEvents.DELTA, UUID.randomUUID(), "{}",
                clock.instant());
        when(stream.readAfter(sessionId, 8, 10, 2)).thenReturn(StreamReader.Result.of(List.of(event)));
        RecordingTransport resumedTransport = new RecordingTransport();
        SseSession resumed = service.open(actorId, actorId, sessionId, resumedTransport, () -> true);
        resumed.pump();
        resumed.drain();

        assertThat(resumedTransport.frames).extracting(SseFrame::event)
                .containsExactly(StreamEvents.SNAPSHOT, StreamEvents.DELTA);
        assertThat(resumedTransport.frames.getFirst().id()).isEqualTo("8");
        assertThat(resumedTransport.frames.getFirst().data()).contains("\"throughSeq\":\"8\"");
        assertThat(resumedTransport.frames.get(1).id()).isEqualTo("9");
        verify(leases, times(2)).acquire(QaPorts.StreamLeaseKind.USER, actorId,
                Duration.ofSeconds(60), 4);
        verify(leases, times(2)).acquire(QaPorts.StreamLeaseKind.SESSION, sessionId,
                Duration.ofSeconds(60), 4);
        verify(leases, times(2)).acquire(QaPorts.StreamLeaseKind.INSTANCE, instanceId,
                Duration.ofSeconds(60), 64);
        verify(leases, times(1)).release(QaPorts.StreamLeaseKind.USER, actorId, "user-token-1");
        verify(leases, times(1)).release(QaPorts.StreamLeaseKind.SESSION, sessionId,
                "session-token-1");
        verify(leases, times(1)).release(QaPorts.StreamLeaseKind.INSTANCE, instanceId,
                "instance-token-1");
        resumed.close();
        verify(leases).release(QaPorts.StreamLeaseKind.USER, actorId, "user-token-2");
        verify(leases).release(QaPorts.StreamLeaseKind.SESSION, sessionId, "session-token-2");
        verify(leases).release(QaPorts.StreamLeaseKind.INSTANCE, instanceId, "instance-token-2");
    }

    @Test
    void outOfOrderEventsReplacePendingSnapshotInsteadOfAppending() {
        when(reads.readConsistentSnapshot(actorId, sessionId, null))
                .thenReturn(consistent(snapshot("5"), stamp(2)),
                        consistent(snapshot("9"), stamp(2)));
        SseSession session = service.open(actorId, actorId, sessionId, transport, () -> true);
        session.drain();
        StreamEvent six = new StreamEvent(6, StreamEvents.DELTA, UUID.randomUUID(), "{}",
                clock.instant());
        StreamEvent eight = new StreamEvent(8, StreamEvents.DELTA, UUID.randomUUID(), "{}",
                clock.instant());
        when(stream.readAfter(sessionId, 5, 10, 2))
                .thenReturn(StreamReader.Result.of(List.of(six, eight)));
        session.pump();
        session.drain();

        assertThat(transport.frames).extracting(SseFrame::event)
                .containsExactly(StreamEvents.SNAPSHOT, StreamEvents.SNAPSHOT);
        assertThat(transport.frames.get(1).id()).isEqualTo("9");
        assertThat(transport.frames.get(1).data()).contains("\"throughSeq\":\"9\"");
        assertThat(session.isClosed()).isFalse();
        session.close();
    }

    @Test
    void authorizationFailureIsReportedAsLeaseUnavailableAndSkipsLeaseAcquire() {
        RuntimeException unexpected = new IllegalStateException("read port unavailable");
        QaFailure unavailable = QaFailure.unavailable();
        when(reads.readConsistentSnapshot(actorId, sessionId, null)).thenThrow(unexpected, unavailable);

        for (RuntimeException cause : List.of(unexpected, unavailable)) {
            assertThatThrownBy(() -> service.open(actorId, actorId, sessionId, transport, () -> true))
                    .isInstanceOfSatisfying(StreamException.class, failure -> {
                        assertThat(failure.code()).isEqualTo(StreamException.Code.LEASE_UNAVAILABLE);
                        assertThat(failure.getCause()).isSameAs(cause);
                    });
        }
        verify(reads, times(2)).readConsistentSnapshot(actorId, sessionId, null);
        verify(leases, never()).acquire(any(), any(), any(), anyInt());
        verify(leases, never()).release(any(), any(), any());
    }

    @Test
    void sessionNotFoundIsDeniedBeforeLeaseAcquire() {
        when(reads.readConsistentSnapshot(actorId, sessionId, null)).thenThrow(QaFailure.notFound());

        assertThatThrownBy(() -> service.open(actorId, actorId, sessionId, transport, () -> true))
                .isInstanceOfSatisfying(StreamException.class,
                        failure -> assertThat(failure.code()).isEqualTo(StreamException.Code.ACCESS_DENIED));
        verify(leases, never()).acquire(any(), any(), any(), anyInt());
        verify(leases, never()).release(any(), any(), any());
    }

    @Test
    void missingAuthorizationStampIsDeniedBeforeLeaseAcquire() {
        when(reads.readConsistentSnapshot(actorId, sessionId, null)).thenReturn(null);

        assertThatThrownBy(() -> service.open(actorId, actorId, sessionId, transport, () -> true))
                .isInstanceOfSatisfying(StreamException.class,
                        failure -> assertThat(failure.code())
                                .isEqualTo(StreamException.Code.ACCESS_DENIED));
        verify(leases, never()).acquire(any(), any(), any(), anyInt());
        verify(leases, never()).release(any(), any(), any());
    }

    @Test
    void leaseStoreFailureIsReportedAsUnavailableWithoutRelease() {
        RuntimeException cause = new IllegalStateException("lease store down");
        when(leases.acquire(QaPorts.StreamLeaseKind.USER, actorId, Duration.ofSeconds(60), 4))
                .thenThrow(cause);

        assertThatThrownBy(() -> service.open(actorId, actorId, sessionId, transport, () -> true))
                .isInstanceOfSatisfying(StreamException.class, failure -> {
                    assertThat(failure.code()).isEqualTo(StreamException.Code.LEASE_UNAVAILABLE);
                    assertThat(failure.getCause()).isSameAs(cause);
                });
        verify(leases, never()).release(any(), any(), any());
    }

    @Test
    void leaseStreamExceptionIsPropagatedWithoutRelease() {
        StreamException failure = new StreamException(StreamException.Code.CONNECTION_LIMITED, "full");
        when(leases.acquire(QaPorts.StreamLeaseKind.USER, actorId, Duration.ofSeconds(60), 4))
                .thenThrow(failure);

        assertThatThrownBy(() -> service.open(actorId, actorId, sessionId, transport, () -> true))
                .isSameAs(failure);
        verify(leases, never()).release(any(), any(), any());
    }

    @Test
    void sessionInitializationFailureReleasesLeaseAndPropagatesOriginalFailure() {
        StreamPayloadCodec failingCodec = mock(StreamPayloadCodec.class);
        IllegalArgumentException failure = new IllegalArgumentException("snapshot encoding failed");
        when(failingCodec.write(any())).thenThrow(failure);
        doThrow(new IllegalStateException("lease store down"))
                .when(leases).release(QaPorts.StreamLeaseKind.USER, actorId, "user-token");
        SseSubscriptionService failingService =
                new SseSubscriptionService(reads, stream, hub, leases, instanceId, settings,
                        failingCodec, clock);

        assertThatThrownBy(() -> failingService.open(actorId, actorId, sessionId, transport, () -> true))
                .isSameAs(failure);
        verify(leases).acquire(QaPorts.StreamLeaseKind.USER, actorId, Duration.ofSeconds(60), 4);
        verify(leases).acquire(QaPorts.StreamLeaseKind.SESSION, sessionId, Duration.ofSeconds(60),
                4);
        verify(leases).acquire(QaPorts.StreamLeaseKind.INSTANCE, instanceId, Duration.ofSeconds(60),
                64);
        verify(leases).release(QaPorts.StreamLeaseKind.USER, actorId, "user-token");
        verify(leases).release(QaPorts.StreamLeaseKind.SESSION, sessionId, "session-token");
        verify(leases).release(QaPorts.StreamLeaseKind.INSTANCE, instanceId, "instance-token");
        assertThat(transport.frames).isEmpty();
    }

    @Test
    void opensFromOneConsistentSnapshotWithoutSeparateOwnershipReads() {
        SseSession session = service.open(actorId, actorId, sessionId, transport, () -> true);
        verify(reads, times(1)).readConsistentSnapshot(actorId, sessionId, null);
        verify(reads, never()).readOwnedSnapshot(any(), any(), any());
        verify(reads, never()).authorizeSubscription(any(), any(), any());
        assertThat(session.isClosed()).isFalse();
        session.close();
    }

    @Test
    void scopedLeasesAcquireUserSessionAndInstanceThenRenewAtomicallyAndReleaseAll() {
        QaPorts.StreamLeasePort port = mock(QaPorts.StreamLeasePort.class);
        UUID instanceId = UUID.randomUUID();
        var userLease = new QaPorts.StreamLease(QaPorts.StreamLeaseKind.USER, actorId, "user-token",
                clock.instant().plusSeconds(60));
        var sessionLease = new QaPorts.StreamLease(QaPorts.StreamLeaseKind.SESSION, sessionId,
                "session-token", clock.instant().plusSeconds(60));
        var instanceLease = new QaPorts.StreamLease(QaPorts.StreamLeaseKind.INSTANCE, instanceId,
                "instance-token", clock.instant().plusSeconds(60));
        SseSettings scoped = new SseSettings(Duration.ofSeconds(15), Duration.ofSeconds(60), 2,
                4096, 10, Duration.ofSeconds(1), 3, 4);
        when(port.acquire(QaPorts.StreamLeaseKind.USER, actorId, Duration.ofSeconds(60), 2))
                .thenReturn(Optional.of(userLease));
        when(port.acquire(QaPorts.StreamLeaseKind.SESSION, sessionId, Duration.ofSeconds(60), 3))
                .thenReturn(Optional.of(sessionLease));
        when(port.acquire(QaPorts.StreamLeaseKind.INSTANCE, instanceId, Duration.ofSeconds(60), 4))
                .thenReturn(Optional.of(instanceLease));
        when(port.renewAll(List.of(userLease, sessionLease, instanceLease), Duration.ofSeconds(60)))
                .thenReturn(true);
        SseSubscriptionService scopedService = new SseSubscriptionService(reads, stream, hub, port,
                instanceId, scoped, codec, clock);

        SseSession session = scopedService.open(actorId, actorId, sessionId, transport, () -> true);
        session.drain();
        verify(port).acquire(QaPorts.StreamLeaseKind.USER, actorId, Duration.ofSeconds(60), 2);
        verify(port).acquire(QaPorts.StreamLeaseKind.SESSION, sessionId, Duration.ofSeconds(60), 3);
        verify(port).acquire(QaPorts.StreamLeaseKind.INSTANCE, instanceId, Duration.ofSeconds(60), 4);
        verify(port).renewAll(List.of(userLease, sessionLease, instanceLease),
                Duration.ofSeconds(60));
        session.close();
        verify(port).release(QaPorts.StreamLeaseKind.USER, actorId, "user-token");
        verify(port).release(QaPorts.StreamLeaseKind.SESSION, sessionId, "session-token");
        verify(port).release(QaPorts.StreamLeaseKind.INSTANCE, instanceId, "instance-token");
    }

    @Test
    void scopedSessionLimitReleasesEarlierScopesAndReportsLimited() {
        QaPorts.StreamLeasePort port = mock(QaPorts.StreamLeasePort.class);
        UUID instanceId = UUID.randomUUID();
        var userLease = new QaPorts.StreamLease(QaPorts.StreamLeaseKind.USER, actorId, "user-token",
                clock.instant().plusSeconds(60));
        when(port.acquire(QaPorts.StreamLeaseKind.USER, actorId, Duration.ofSeconds(60), 4))
                .thenReturn(Optional.of(userLease));
        when(port.acquire(QaPorts.StreamLeaseKind.SESSION, sessionId, Duration.ofSeconds(60), 4))
                .thenReturn(Optional.empty());
        SseSubscriptionService scopedService = new SseSubscriptionService(reads, stream, hub, port,
                instanceId, settings, codec, clock);

        assertThatThrownBy(() -> scopedService.open(actorId, actorId, sessionId, transport, () -> true))
                .isInstanceOfSatisfying(StreamException.class,
                        failure -> assertThat(failure.code())
                                .isEqualTo(StreamException.Code.CONNECTION_LIMITED));
        verify(port).release(QaPorts.StreamLeaseKind.USER, actorId, "user-token");
        verify(port, never()).acquire(org.mockito.ArgumentMatchers.eq(QaPorts.StreamLeaseKind.INSTANCE),
                any(), any(), anyInt());
        assertThat(transport.frames).isEmpty();
    }

    @Test
    void scopedAtomicRenewFailureClosesBeforeDeliveringPrivateDelta() {
        QaPorts.StreamLeasePort port = mock(QaPorts.StreamLeasePort.class);
        UUID instanceId = UUID.randomUUID();
        var userLease = new QaPorts.StreamLease(QaPorts.StreamLeaseKind.USER, actorId, "user-token",
                clock.instant().plusSeconds(60));
        var sessionLease = new QaPorts.StreamLease(QaPorts.StreamLeaseKind.SESSION, sessionId,
                "session-token", clock.instant().plusSeconds(60));
        var instanceLease = new QaPorts.StreamLease(QaPorts.StreamLeaseKind.INSTANCE, instanceId,
                "instance-token", clock.instant().plusSeconds(60));
        when(port.acquire(QaPorts.StreamLeaseKind.USER, actorId, Duration.ofSeconds(60), 4))
                .thenReturn(Optional.of(userLease));
        when(port.acquire(QaPorts.StreamLeaseKind.SESSION, sessionId, Duration.ofSeconds(60), 4))
                .thenReturn(Optional.of(sessionLease));
        when(port.acquire(QaPorts.StreamLeaseKind.INSTANCE, instanceId, Duration.ofSeconds(60), 64))
                .thenReturn(Optional.of(instanceLease));
        when(port.renewAll(any(), any())).thenReturn(true, false);
        SseSubscriptionService scopedService = new SseSubscriptionService(reads, stream, hub, port,
                instanceId, settings, codec, clock);
        SseSession session = scopedService.open(actorId, actorId, sessionId, transport, () -> true);
        session.drain();
        StreamEvent delta = new StreamEvent(6, StreamEvents.DELTA, UUID.randomUUID(),
                "{\"answerVersionId\":\"a\",\"channel\":\"CONTENT\",\"textAppend\":\"hidden\"}",
                clock.instant());
        when(stream.readAfter(sessionId, 5, 10, 2)).thenReturn(StreamReader.Result.of(List.of(delta)));
        hub.signal(sessionId, 6);
        session.pump();
        session.drain();

        assertThat(transport.frames).extracting(SseFrame::event)
                .containsExactly(StreamEvents.SNAPSHOT, StreamEvents.SUBSCRIPTION_CLOSED);
        assertThat(session.isClosed()).isTrue();
        verify(port).release(QaPorts.StreamLeaseKind.USER, actorId, "user-token");
        verify(port).release(QaPorts.StreamLeaseKind.SESSION, sessionId, "session-token");
        verify(port).release(QaPorts.StreamLeaseKind.INSTANCE, instanceId, "instance-token");
    }

    @Test
    void deletionWatermarkRaceDuringResnapshotClosesWithoutPrivateReplacement() {
        when(reads.readConsistentSnapshot(actorId, sessionId, null))
                .thenReturn(consistent(snapshot("5"), stamp(2)),
                        consistent(snapshot("9"), stamp(3)));
        SseSession session = service.open(actorId, actorId, sessionId, transport, () -> true);
        session.drain();
        session.pump();
        when(stream.readAfter(sessionId, 5, 10, 2)).thenReturn(StreamReader.Result.gapFound());
        hub.signal(sessionId, 8);
        session.pump();
        session.drain();

        assertThat(transport.frames).extracting(SseFrame::event)
                .containsExactly(StreamEvents.SNAPSHOT, StreamEvents.SUBSCRIPTION_CLOSED);
        assertThat(session.isClosed()).isTrue();
        verify(reads, never()).readOwnedSnapshot(any(), any(), any());
    }

    @Test
    void lostWakeIsRecoveredByBoundedFallbackCatchUp() {
        SseSession session = service.open(actorId, actorId, sessionId, transport, () -> true);
        session.drain();
        StreamEvent delta = new StreamEvent(6, StreamEvents.DELTA, UUID.randomUUID(),
                "{\"answerVersionId\":\"a\",\"channel\":\"CONTENT\",\"textAppend\":\"恢复\"}",
                clock.instant());
        when(stream.readAfter(sessionId, 5, 10, 2)).thenReturn(StreamReader.Result.of(List.of(delta)));
        clock.advance(Duration.ofSeconds(1));
        session.pump();
        session.drain();

        assertThat(transport.frames).extracting(SseFrame::event)
                .containsExactly(StreamEvents.SNAPSHOT, StreamEvents.DELTA);
        assertThat(transport.frames.get(1).id()).isEqualTo("6");
    }

    @Test
    void twoInstancesDeliverTheSameCommittedEventWithIndependentCursors() {
        InMemoryStreamWakeHub hubA = new InMemoryStreamWakeHub();
        InMemoryStreamWakeHub hubB = new InMemoryStreamWakeHub();
        QaPorts.StreamLeasePort leasesA = mock(QaPorts.StreamLeasePort.class);
        QaPorts.StreamLeasePort leasesB = mock(QaPorts.StreamLeasePort.class);
        UUID instanceAId = UUID.randomUUID();
        UUID instanceBId = UUID.randomUUID();
        stubScopedLeases(leasesA, actorId, sessionId, instanceAId,
                lease(QaPorts.StreamLeaseKind.USER, actorId, "user-token-a"),
                lease(QaPorts.StreamLeaseKind.SESSION, sessionId, "session-token-a"),
                lease(QaPorts.StreamLeaseKind.INSTANCE, instanceAId, "instance-token-a"));
        stubScopedLeases(leasesB, actorId, sessionId, instanceBId,
                lease(QaPorts.StreamLeaseKind.USER, actorId, "user-token-b"),
                lease(QaPorts.StreamLeaseKind.SESSION, sessionId, "session-token-b"),
                lease(QaPorts.StreamLeaseKind.INSTANCE, instanceBId, "instance-token-b"));
        SseSubscriptionService instanceA = new SseSubscriptionService(reads, stream, hubA, leasesA,
                instanceAId, settings, codec, clock);
        SseSubscriptionService instanceB = new SseSubscriptionService(reads, stream, hubB, leasesB,
                instanceBId, settings, codec, clock);
        RecordingTransport transportA = new RecordingTransport();
        RecordingTransport transportB = new RecordingTransport();
        SseSession sessionA = instanceA.open(actorId, actorId, sessionId, transportA, () -> true);
        SseSession sessionB = instanceB.open(actorId, actorId, sessionId, transportB, () -> true);
        sessionA.drain();
        sessionB.drain();
        StreamEvent delta = new StreamEvent(6, StreamEvents.DELTA, UUID.randomUUID(),
                "{\"answerVersionId\":\"a\",\"channel\":\"THINKING\",\"textAppend\":\"思考\"}",
                clock.instant());
        when(stream.readAfter(sessionId, 5, 10, 2)).thenReturn(StreamReader.Result.of(List.of(delta)));
        hubA.signal(sessionId, 6);
        hubB.signal(sessionId, 6);
        sessionA.pump();
        sessionB.pump();
        sessionA.drain();
        sessionB.drain();

        for (RecordingTransport transport : List.of(transportA, transportB)) {
            assertThat(transport.frames).extracting(SseFrame::event)
                    .containsExactly(StreamEvents.SNAPSHOT, StreamEvents.DELTA);
            assertThat(transport.frames.get(1).id()).isEqualTo("6");
            assertThat(transport.frames.get(1).data()).contains("思考");
        }
        sessionA.close();
        verify(leasesA).release(QaPorts.StreamLeaseKind.USER, actorId, "user-token-a");
        verify(leasesA).release(QaPorts.StreamLeaseKind.SESSION, sessionId, "session-token-a");
        verify(leasesA).release(QaPorts.StreamLeaseKind.INSTANCE, instanceAId, "instance-token-a");
        assertThat(sessionB.isClosed()).isFalse();
        sessionB.close();
        verify(leasesB).release(QaPorts.StreamLeaseKind.USER, actorId, "user-token-b");
        verify(leasesB).release(QaPorts.StreamLeaseKind.SESSION, sessionId, "session-token-b");
        verify(leasesB).release(QaPorts.StreamLeaseKind.INSTANCE, instanceBId, "instance-token-b");
    }

    @Test
    void slowSubscriptionClosesWithoutBlockingHealthyPeerOnSameSession() {
        StreamEvent sixth = new StreamEvent(6, StreamEvents.DELTA, UUID.randomUUID(),
                "{\"answerVersionId\":\"a\",\"channel\":\"CONTENT\",\"textAppend\":\"xxxx\"}",
                clock.instant());
        StreamEvent seventh = new StreamEvent(7, StreamEvents.DELTA, UUID.randomUUID(),
                "{\"answerVersionId\":\"a\",\"channel\":\"CONTENT\",\"textAppend\":\"yyyy\"}",
                clock.instant());
        int frameBytes = SseFrame.event(sixth).byteSize();
        SseSettings exactBudget = new SseSettings(Duration.ofSeconds(15), Duration.ofSeconds(60), 4,
                frameBytes, 10, Duration.ofSeconds(1));
        service = new SseSubscriptionService(reads, stream, hub, leases, instanceId, exactBudget,
                codec, clock);
        var firstUserLease = lease(QaPorts.StreamLeaseKind.USER, actorId, "user-token-1");
        var secondUserLease = lease(QaPorts.StreamLeaseKind.USER, actorId, "user-token-2");
        var firstSessionLease = lease(QaPorts.StreamLeaseKind.SESSION, sessionId,
                "session-token-1");
        var secondSessionLease = lease(QaPorts.StreamLeaseKind.SESSION, sessionId,
                "session-token-2");
        var firstInstanceLease = lease(QaPorts.StreamLeaseKind.INSTANCE, instanceId,
                "instance-token-1");
        var secondInstanceLease = lease(QaPorts.StreamLeaseKind.INSTANCE, instanceId,
                "instance-token-2");
        when(leases.acquire(QaPorts.StreamLeaseKind.USER, actorId, Duration.ofSeconds(60), 4))
                .thenReturn(Optional.of(firstUserLease), Optional.of(secondUserLease));
        when(leases.acquire(QaPorts.StreamLeaseKind.SESSION, sessionId, Duration.ofSeconds(60), 4))
                .thenReturn(Optional.of(firstSessionLease), Optional.of(secondSessionLease));
        when(leases.acquire(QaPorts.StreamLeaseKind.INSTANCE, instanceId, Duration.ofSeconds(60),
                64)).thenReturn(Optional.of(firstInstanceLease), Optional.of(secondInstanceLease));
        RecordingTransport slowTransport = new RecordingTransport();
        RecordingTransport healthyTransport = new RecordingTransport();
        SseSession slow = service.open(actorId, actorId, sessionId, slowTransport, () -> true);
        SseSession healthy = service.open(actorId, actorId, sessionId, healthyTransport, () -> true);
        slow.drain();
        healthy.drain();

        List<StreamEvent> available = new ArrayList<>(List.of(sixth));
        when(stream.readAfter(org.mockito.ArgumentMatchers.eq(sessionId), anyLong(),
                anyInt(), org.mockito.ArgumentMatchers.eq(2L))).thenAnswer(invocation -> {
                    long after = invocation.getArgument(1);
                    return StreamReader.Result.of(available.stream()
                            .filter(event -> event.seq() > after).toList());
                });
        hub.signal(sessionId, 6);
        slow.pump();
        healthy.pump();
        healthy.drain();
        assertThat(healthyTransport.frames).extracting(SseFrame::event)
                .containsExactly(StreamEvents.SNAPSHOT, StreamEvents.DELTA);

        available.add(seventh);
        hub.signal(sessionId, 7);
        slow.pump();
        healthy.pump();
        slow.drain();
        healthy.drain();

        assertThat(slowTransport.frames).extracting(SseFrame::event)
                .containsExactly(StreamEvents.SNAPSHOT, StreamEvents.SUBSCRIPTION_CLOSED);
        assertThat(slow.isClosed()).isTrue();
        assertThat(healthyTransport.frames).extracting(SseFrame::event)
                .containsExactly(StreamEvents.SNAPSHOT, StreamEvents.DELTA, StreamEvents.DELTA);
        assertThat(healthyTransport.frames.get(2).id()).isEqualTo("7");
        assertThat(healthy.isClosed()).isFalse();
        healthy.close();
    }

    private QaPorts.StreamLease lease(QaPorts.StreamLeaseKind kind, UUID subjectId, String token) {
        return new QaPorts.StreamLease(kind, subjectId, token, clock.instant().plusSeconds(60));
    }

    private void stubScopedLeases(QaPorts.StreamLeasePort port, UUID accountId,
            UUID targetSessionId, UUID targetInstanceId, QaPorts.StreamLease user,
            QaPorts.StreamLease session, QaPorts.StreamLease instance) {
        when(port.acquire(QaPorts.StreamLeaseKind.USER, accountId, Duration.ofSeconds(60), 4))
                .thenReturn(Optional.of(user));
        when(port.acquire(QaPorts.StreamLeaseKind.SESSION, targetSessionId, Duration.ofSeconds(60),
                4)).thenReturn(Optional.of(session));
        when(port.acquire(QaPorts.StreamLeaseKind.INSTANCE, targetInstanceId, Duration.ofSeconds(60),
                64)).thenReturn(Optional.of(instance));
        when(port.renewAll(any(), any())).thenReturn(true);
    }

    private List<QaPorts.StreamLease> defaultLeaseList() {
        return List.of(userLease, sessionLease, instanceLease);
    }

    private void verifyDefaultLeasesReleasedOnce() {
        verify(leases, times(1)).release(QaPorts.StreamLeaseKind.USER, actorId, "user-token");
        verify(leases, times(1)).release(QaPorts.StreamLeaseKind.SESSION, sessionId,
                "session-token");
        verify(leases, times(1)).release(QaPorts.StreamLeaseKind.INSTANCE, instanceId,
                "instance-token");
    }

    private QaViews.SessionSnapshot snapshot(String throughSeq) {
        return new QaViews.SessionSnapshot(sessionId, null, "1", throughSeq, null, null, null, null,
                List.of(), List.of(), QaViews.ContextUsage.unavailable(), List.of(), null, null,
                null);
    }

    private QaPorts.AccessStamp stamp(long deleteRevision) {
        return new QaPorts.AccessStamp(actorId, deleteRevision, 1);
    }

    private QaPorts.ConsistentSnapshot consistent(QaViews.SessionSnapshot snapshot,
            QaPorts.AccessStamp stamp) {
        return new QaPorts.ConsistentSnapshot(snapshot, stamp);
    }

    private static final class RecordingTransport implements SseTransport {
        final List<SseFrame> frames = new ArrayList<>();
        boolean completed;
        Throwable error;
        RuntimeException sendFailure;
        RuntimeException completeFailure;
        int completeCalls;
        int errorCalls;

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
            completeCalls++;
            if (completeFailure != null) {
                throw completeFailure;
            }
        }

        @Override
        public void completeWithError(Throwable failure) {
            error = failure;
            completed = true;
            errorCalls++;
            if (completeFailure != null) {
                throw completeFailure;
            }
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
