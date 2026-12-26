package io.github.iy88.project2.stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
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
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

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
    private RecordingTransport transport;
    private SseSubscriptionService service;
    private SseSettings settings;

    @BeforeEach
    void setUp() {
        reads = mock(QaPorts.QaReadPort.class);
        stream = mock(StreamReader.class);
        transport = new RecordingTransport();
        settings = new SseSettings(Duration.ofSeconds(15), 4096, 10,
                Duration.ofSeconds(1));
        when(reads.readConsistentSnapshot(actorId, sessionId, null))
                .thenReturn(consistent(snapshot("5"), stamp(2)));
        when(reads.authorizeSubscription(org.mockito.ArgumentMatchers.eq(actorId),
                org.mockito.ArgumentMatchers.eq(sessionId), any())).thenReturn(stamp(2));
        when(stream.readAfter(sessionId, 5, 10, 2)).thenReturn(StreamReader.Result.of(List.of()));
        service = new SseSubscriptionService(reads, stream, hub, settings, codec,
                clock);
    }

    @Test
    void incrementalOpenPathChangeAndGapNeverSendHistoryOrReadASnapshot() {
        when(reads.readStreamCursor(actorId, sessionId))
                .thenReturn(new QaPorts.StreamCursor(stamp(2), 5), new QaPorts.StreamCursor(stamp(2), 12));
        StreamEvent change = new StreamEvent(6, StreamEvents.PATH_CHANGED, null,
                "{\"messages\":[\"old history\"]}", clock.instant());
        StreamEvent delta = new StreamEvent(7, StreamEvents.DELTA, UUID.randomUUID(),
                "{\"textAppend\":\"新内容\"}", clock.instant());
        when(stream.readAfter(sessionId, 5, 10, 2)).thenReturn(StreamReader.Result.of(List.of(change, delta)));
        when(stream.readAfter(sessionId, 7, 10, 2)).thenReturn(StreamReader.Result.gapFound());
        try (SseSession session = service.open(actorId, sessionId, transport, () -> true, true)) {
            session.pump();
            session.drain();
            hub.signal(sessionId, 12);
            session.pump();
            session.drain();
            assertThat(transport.frames).extracting(SseFrame::event)
                    .containsExactly("sync", "sync", "delta", "sync");
            assertThat(transport.frames).extracting(SseFrame::id).containsExactly("5", "6", "7", "12");
            assertThat(transport.frames).extracting(SseFrame::data)
                    .containsExactly("{\"historyRevision\":\"1\"}", "{}", delta.data(), "{\"historyRevision\":\"1\"}");
            verify(reads, never()).readConsistentSnapshot(any(), any(), any());
        }
    }

    @Test
    void sendsSnapshotThenOrderedBusinessEventsAndHeartbeatComments() {
        SseSession session = service.open(actorId, sessionId, transport, () -> true);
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
    }

    @Test
    void revokedAccessClearsQueuedPrivateEventsAndClosesWithoutSequence() {
        SseSession session = service.open(actorId, sessionId, transport, () -> true);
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
    }

    @Test
    void slowClientQueueBoundDiscardsPendingDataAndCloses() {
        SseSettings small = new SseSettings(Duration.ofSeconds(15), 300, 10,
                Duration.ofSeconds(1));
        service = new SseSubscriptionService(reads, stream, hub, small, codec,
                clock);
        SseSession session = service.open(actorId, sessionId, transport, () -> true);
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
    }

    @Test
    void gapReplacesPendingBufferWithFreshSnapshotReplacement() {
        when(reads.readConsistentSnapshot(actorId, sessionId, null))
                .thenReturn(consistent(snapshot("5"), stamp(2)),
                        consistent(snapshot("9"), stamp(2)));
        SseSession session = service.open(actorId, sessionId, transport, () -> true);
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
    void allowsIndependentSubscriptionsBeyondFormerAccountSessionAndInstanceCaps() {
        List<SseSession> sessions = new java.util.ArrayList<>();
        try {
            for (int i = 0; i < 70; i++) {
                var target = new RecordingTransport();
                var opened = service.open(actorId, sessionId, target, () -> true);
                sessions.add(opened);
                opened.drain();
                assertThat(target.frames).extracting(SseFrame::event).containsExactly(StreamEvents.SNAPSHOT);
            }
            sessions.getFirst().close();
            assertThat(sessions.subList(1, sessions.size())).noneMatch(SseSession::isClosed);
        } finally {
            sessions.forEach(SseSession::close);
        }
    }

    @Test
    void joiningAfterAMissedWakeSharesTheReadButOnlyReceivesEventsAfterItsOwnSnapshot() {
        var late = new RecordingTransport();
        when(reads.readConsistentSnapshot(actorId, sessionId, null))
                .thenReturn(consistent(snapshot("5"), stamp(2)), consistent(snapshot("6"), stamp(2)));
        try (var first = service.open(actorId, sessionId, transport)) {
            first.pump();
            first.drain();
            var sixth = new StreamEvent(6, StreamEvents.DELTA, UUID.randomUUID(), "{}", clock.instant());
            var seventh = new StreamEvent(7, StreamEvents.DELTA, UUID.randomUUID(), "{}", clock.instant());
            when(stream.readAfter(sessionId, 5, 10, 2)).thenReturn(StreamReader.Result.of(List.of(sixth, seventh)));
            try (var second = service.open(actorId, sessionId, late)) {
                second.pump();
                first.pump();
                first.drain();
                second.drain();
                assertThat(transport.frames).extracting(SseFrame::id).containsExactly("5", "6", "7");
                assertThat(late.frames).extracting(SseFrame::id).containsExactly("6", "7");
                verify(stream, times(2)).readAfter(sessionId, 5, 10, 2);
            }
        }
    }

    @Test
    void coalescesWakesAndFallbackWhileEachSubscriberRechecksItsOwnLogin() {
        var other = new RecordingTransport();
        var valid = new AtomicBoolean(true);
        try (var first = service.open(actorId, sessionId, transport, valid::get);
                var second = service.open(actorId, sessionId, other)) {
            first.pump();
            second.pump();
            first.drain();
            second.drain();
            clock.advance(Duration.ofMillis(800));
            first.pump();
            second.pump();
            verify(stream).readAfter(sessionId, 5, 10, 2);
            verify(reads, times(2)).authorizeSubscription(any(), any(), any());
            clock.advance(Duration.ofMillis(200));
            first.pump();
            second.pump();
            verify(stream, times(2)).readAfter(sessionId, 5, 10, 2);

            var event = new StreamEvent(6, StreamEvents.DELTA, UUID.randomUUID(), "{}", clock.instant());
            when(stream.readAfter(sessionId, 5, 10, 2)).thenReturn(StreamReader.Result.of(List.of(event)));
            hub.signal(sessionId, 6);
            hub.signal(sessionId, 6);
            second.pump();
            hub.signal(sessionId, 6); // Redis echo after the local read has completed.
            first.pump();
            verify(stream, never()).readAfter(sessionId, 6, 10, 2);
            valid.set(false);
            first.drain();
            second.drain();
            verify(stream, times(3)).readAfter(sessionId, 5, 10, 2);
            assertThat(transport.frames).extracting(SseFrame::event)
                    .containsExactly(StreamEvents.SNAPSHOT, StreamEvents.SUBSCRIPTION_CLOSED);
            assertThat(other.frames).extracting(SseFrame::event)
                    .containsExactly(StreamEvents.SNAPSHOT, StreamEvents.DELTA);
        }
    }

    @Test
    void saturatedReadBudgetDefersOtherSessionsAndPreservesWakeDuringRead() throws Exception {
        var otherId = UUID.randomUUID();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var limited = new SseSettings(Duration.ofSeconds(15), 4096, 10, Duration.ofSeconds(15), 1);
        var instance = new SseSubscriptionService(reads, stream, hub, limited, codec, clock);
        when(reads.readConsistentSnapshot(actorId, otherId, null))
                .thenReturn(consistent(snapshot("5"), stamp(2)));
        when(stream.readAfter(otherId, 5, 10, 2)).thenReturn(StreamReader.Result.of(List.of()));
        when(stream.readAfter(sessionId, 5, 10, 2)).thenAnswer(ignored -> {
            entered.countDown();
            assertThat(release.await(5, TimeUnit.SECONDS)).isTrue();
            return StreamReader.Result.of(List.of());
        });
        try (var first = instance.open(actorId, sessionId, transport);
                var second = instance.open(actorId, otherId, new RecordingTransport())) {
            var worker = Thread.ofVirtual().start(first::pump);
            try {
                assertThat(entered.await(3, TimeUnit.SECONDS)).isTrue();
                hub.signal(sessionId, 6);
                second.pump();
                verify(stream, never()).readAfter(otherId, 5, 10, 2);
                assertThat(second.isClosed()).isFalse();
            } finally {
                release.countDown();
                worker.join();
            }
            first.pump();
            verify(stream, times(2)).readAfter(sessionId, 5, 10, 2);
            clock.advance(Duration.ofMillis(251));
            second.pump();
            verify(stream).readAfter(otherId, 5, 10, 2);
        }
    }

    @Test
    void enforcesOwnershipBeforeSubscription() {
        when(reads.readConsistentSnapshot(actorId, sessionId, null))
                .thenReturn(consistent(snapshot("5"),
                        new QaPorts.AccessStamp(UUID.randomUUID(), 2, 1)));
        assertThatThrownBy(() -> service.open(actorId, sessionId, transport, () -> true))
                .isInstanceOfSatisfying(StreamException.class,
                        failure -> assertThat(failure.code())
                                .isEqualTo(StreamException.Code.ACCESS_DENIED));
    }

    @Test
    void revokedLoginDiscardsQueuedSnapshotBeforeFirstWrite() {
        var valid = new java.util.concurrent.atomic.AtomicBoolean(true);
        var session = service.open(actorId, sessionId, transport, valid::get);
        valid.set(false);
        session.drain();
        assertThat(transport.frames).extracting(SseFrame::event).containsExactly(StreamEvents.SUBSCRIPTION_CLOSED);
    }

    @Test
    void transportFailureClearsPendingAndCompletesWithError() {
        RuntimeException failure = new IllegalStateException("socket closed");
        transport.sendFailure = failure;
        SseSession session = service.open(actorId, sessionId, transport, () -> true);
        session.drain();

        assertThat(transport.error).isSameAs(failure);
        assertThat(transport.completed).isTrue();
        assertThat(session.isClosed()).isTrue();
    }

    @Test
    void heartbeatStartsAtConfiguredIntervalAndDoesNotRepeatWithoutTimeAdvance() {
        SseSession session = service.open(actorId, sessionId, transport, () -> true);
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
        SseSession session = service.open(actorId, sessionId, transport, () -> true);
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
    void slowClientQueueBoundaryKeepsFittingFramesAndClosesWhenNextFrameExceedsBudget() {
        StreamEvent first = new StreamEvent(6, StreamEvents.DELTA, UUID.randomUUID(), "{}",
                clock.instant());
        StreamEvent second = new StreamEvent(7, StreamEvents.DELTA, UUID.randomUUID(), "{}",
                clock.instant());
        StreamEvent third = new StreamEvent(8, StreamEvents.DELTA, UUID.randomUUID(), "{}",
                clock.instant());
        int frameBytes = SseFrame.event(first).byteSize();
        SseSettings exactBudget = new SseSettings(Duration.ofSeconds(15), frameBytes, 10, Duration.ofSeconds(1));
        service = new SseSubscriptionService(reads, stream, hub, exactBudget,
                codec, clock);
        SseSession session = service.open(actorId, sessionId, transport, () -> true);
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

        int sentFrames = transport.frames.size();
        session.pump();
        session.drain();
        session.close();
        assertThat(transport.frames).hasSize(sentFrames);
    }

    @Test
    void transportFailureDuringDeliveryClearsPendingFramesAndCloses() {
        SseSession session = service.open(actorId, sessionId, transport, () -> true);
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
    }

    @Test
    void closeDiscardsPendingFramesAndIgnoresTransportCompletionFailure() {
        SseSession session = service.open(actorId, sessionId, transport, () -> true);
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
    }

    @Test
    void reconnectAfterTransportFailureStartsFromFreshSnapshot() {
        when(reads.readConsistentSnapshot(actorId, sessionId, null))
                .thenReturn(consistent(snapshot("5"), stamp(2)),
                        consistent(snapshot("8"), stamp(2)));
        RecordingTransport firstTransport = new RecordingTransport();
        firstTransport.sendFailure = new IllegalStateException("broken pipe");
        SseSession first = service.open(actorId, sessionId, firstTransport, () -> true);
        first.drain();
        assertThat(first.isClosed()).isTrue();
        assertThat(first.isTerminated()).isTrue();

        StreamEvent event = new StreamEvent(9, StreamEvents.DELTA, UUID.randomUUID(), "{}",
                clock.instant());
        when(stream.readAfter(sessionId, 8, 10, 2)).thenReturn(StreamReader.Result.of(List.of(event)));
        RecordingTransport resumedTransport = new RecordingTransport();
        SseSession resumed = service.open(actorId, sessionId, resumedTransport, () -> true);
        resumed.pump();
        resumed.drain();

        assertThat(resumedTransport.frames).extracting(SseFrame::event)
                .containsExactly(StreamEvents.SNAPSHOT, StreamEvents.DELTA);
        assertThat(resumedTransport.frames.getFirst().id()).isEqualTo("8");
        assertThat(resumedTransport.frames.getFirst().data()).contains("\"throughSeq\":\"8\"");
        assertThat(resumedTransport.frames.get(1).id()).isEqualTo("9");
        resumed.close();
    }

    @Test
    void outOfOrderEventsReplacePendingSnapshotInsteadOfAppending() {
        when(reads.readConsistentSnapshot(actorId, sessionId, null))
                .thenReturn(consistent(snapshot("5"), stamp(2)),
                        consistent(snapshot("9"), stamp(2)));
        SseSession session = service.open(actorId, sessionId, transport, () -> true);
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
    void authorizationFailureIsReportedAsSubscriptionUnavailable() {
        RuntimeException unexpected = new IllegalStateException("read port unavailable");
        QaFailure unavailable = QaFailure.unavailable();
        when(reads.readConsistentSnapshot(actorId, sessionId, null)).thenThrow(unexpected, unavailable);

        for (RuntimeException cause : List.of(unexpected, unavailable)) {
            assertThatThrownBy(() -> service.open(actorId, sessionId, transport, () -> true))
                    .isInstanceOfSatisfying(StreamException.class, failure -> {
                        assertThat(failure.code()).isEqualTo(StreamException.Code.SUBSCRIPTION_UNAVAILABLE);
                        assertThat(failure.getCause()).isSameAs(cause);
                    });
        }
        verify(reads, times(2)).readConsistentSnapshot(actorId, sessionId, null);
    }

    @Test
    void sessionNotFoundIsDeniedBeforeSubscription() {
        when(reads.readConsistentSnapshot(actorId, sessionId, null)).thenThrow(QaFailure.notFound());

        assertThatThrownBy(() -> service.open(actorId, sessionId, transport, () -> true))
                .isInstanceOfSatisfying(StreamException.class,
                        failure -> assertThat(failure.code()).isEqualTo(StreamException.Code.ACCESS_DENIED));
    }

    @Test
    void missingAuthorizationStampIsDeniedBeforeSubscription() {
        when(reads.readConsistentSnapshot(actorId, sessionId, null)).thenReturn(null);

        assertThatThrownBy(() -> service.open(actorId, sessionId, transport, () -> true))
                .isInstanceOfSatisfying(StreamException.class,
                        failure -> assertThat(failure.code())
                                .isEqualTo(StreamException.Code.ACCESS_DENIED));
    }

    @Test
    void sessionInitializationFailurePropagatesOriginalFailure() {
        StreamPayloadCodec failingCodec = mock(StreamPayloadCodec.class);
        IllegalArgumentException failure = new IllegalArgumentException("snapshot encoding failed");
        when(failingCodec.write(any())).thenThrow(failure);
        SseSubscriptionService failingService =
                new SseSubscriptionService(reads, stream, hub, settings,
                        failingCodec, clock);

        assertThatThrownBy(() -> failingService.open(actorId, sessionId, transport, () -> true))
                .isSameAs(failure);
        assertThat(transport.frames).isEmpty();
    }

    @Test
    void opensFromOneConsistentSnapshotWithoutSeparateOwnershipReads() {
        SseSession session = service.open(actorId, sessionId, transport, () -> true);
        verify(reads, times(1)).readConsistentSnapshot(actorId, sessionId, null);
        verify(reads, never()).readOwnedSnapshot(any(), any(), any());
        verify(reads, never()).authorizeSubscription(any(), any(), any());
        assertThat(session.isClosed()).isFalse();
        session.close();
    }

    @Test
    void deletionWatermarkRaceDuringResnapshotClosesWithoutPrivateReplacement() {
        when(reads.readConsistentSnapshot(actorId, sessionId, null))
                .thenReturn(consistent(snapshot("5"), stamp(2)),
                        consistent(snapshot("9"), stamp(3)));
        SseSession session = service.open(actorId, sessionId, transport, () -> true);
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
        SseSession session = service.open(actorId, sessionId, transport, () -> true);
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
        SseSubscriptionService instanceA = new SseSubscriptionService(reads, stream, hubA, settings, codec, clock);
        SseSubscriptionService instanceB = new SseSubscriptionService(reads, stream, hubB, settings, codec, clock);
        RecordingTransport transportA = new RecordingTransport();
        RecordingTransport transportB = new RecordingTransport();
        SseSession sessionA = instanceA.open(actorId, sessionId, transportA, () -> true);
        SseSession sessionB = instanceB.open(actorId, sessionId, transportB, () -> true);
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
        assertThat(sessionB.isClosed()).isFalse();
        sessionB.close();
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
        SseSettings exactBudget = new SseSettings(Duration.ofSeconds(15), frameBytes, 10, Duration.ofSeconds(1));
        service = new SseSubscriptionService(reads, stream, hub, exactBudget,
                codec, clock);
        RecordingTransport slowTransport = new RecordingTransport();
        RecordingTransport healthyTransport = new RecordingTransport();
        SseSession slow = service.open(actorId, sessionId, slowTransport, () -> true);
        SseSession healthy = service.open(actorId, sessionId, healthyTransport, () -> true);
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
