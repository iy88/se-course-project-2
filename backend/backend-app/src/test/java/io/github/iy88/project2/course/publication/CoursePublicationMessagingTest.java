package io.github.iy88.project2.course.publication;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.contracts.course.IndexMessageCodec;
import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageEnvelopeCodec;
import io.github.iy88.project2.core.async.message.MessageKind;
import io.github.iy88.project2.core.async.message.MessagePublisher;
import io.github.iy88.project2.core.async.outbox.OutboxPublisher;
import io.github.iy88.project2.core.async.outbox.OutboxRecord;
import io.github.iy88.project2.core.async.outbox.OutboxStore;
import io.github.iy88.project2.core.async.outbox.PublishOutcome;
import io.github.iy88.project2.core.async.runtime.AsyncRuntimeState;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;

class CoursePublicationMessagingTest {
    private final RuntimeStateStore runtime = mock(RuntimeStateStore.class);
    private final OutboxStore outbox = mock(OutboxStore.class);
    private final Instant now = Instant.parse("2026-12-13T10:00:00Z");
    private final CoursePublicationRuntimeSettings settings =
            new CoursePublicationRuntimeSettings(3, 1_000, 1_000, 4, 1_000);

    @Test
    void publishesOnlyTheCourseSearchRouteForTheOpenRecoveryEpoch() {
        UUID epoch = UUID.randomUUID();
        when(runtime.current()).thenReturn(Optional.of(new AsyncRuntimeState(
                AsyncRuntimeState.GateState.OPEN, epoch, "1")));
        UUID messageId = UUID.randomUUID();
        UUID courseId = UUID.randomUUID();
        UUID contentId = UUID.randomUUID();
        String payload = "{\"kind\":\"COURSE\",\"subjectId\":\"" + courseId
                + "\",\"candidateId\":\"" + contentId
                + "\",\"publicationEpoch\":1,\"inputDigest\":\"digest\"}";
        var envelope = new MessageEnvelope(messageId, epoch, MessageKind.TASK, "1", "course",
                "course.publication", courseId, 1, contentId, IndexMessageCodec.DESTINATION,
                IndexMessageCodec.COURSE_ROUTING_KEY, 1, payload, null, null);
        when(outbox.due(epoch, CoursePublicationMessaging.COURSE_SEARCH_ROUTE, 3, now))
                .thenReturn(List.of(new OutboxRecord(envelope, 0)));
        when(outbox.recordConfirmed(messageId, epoch, now)).thenReturn(true);
        MessagePublisher transport = (sent, body) -> {
            assertThat(sent.messageId()).isEqualTo(messageId);
            assertThat(sent.routingKey()).isEqualTo("course.search");
            assertThat(new MessageEnvelopeCodec().decode(body)).isEqualTo(sent);
            return PublishOutcome.CONFIRMED;
        };
        try (var messaging = messaging(transport)) {
            messaging.publishImmediately();
        }
        verify(outbox).due(epoch, CoursePublicationMessaging.COURSE_SEARCH_ROUTE, 3, now);
        verify(outbox).recordConfirmed(messageId, epoch, now);
    }

    @Test
    void closedGateSkipsTheOutboxAndCloseDestroysTheOwnedConnection() {
        when(runtime.current()).thenReturn(Optional.of(new AsyncRuntimeState(
                AsyncRuntimeState.GateState.FENCED, UUID.randomUUID(), "1")));
        CachingConnectionFactory connection = mock(CachingConnectionFactory.class);
        var messaging = new CoursePublicationMessaging(runtime, outbox, Clock.fixed(now, ZoneOffset.UTC),
                connection, settings);
        messaging.publishImmediately();
        messaging.close();
        verifyNoInteractions(outbox);
        verify(connection).destroy();
    }

    private CoursePublicationMessaging messaging(MessagePublisher transport) {
        var publisher = new OutboxPublisher(outbox, transport, new MessageEnvelopeCodec());
        return new CoursePublicationMessaging(runtime, Clock.fixed(now, ZoneOffset.UTC), settings,
                publisher, null);
    }
}
