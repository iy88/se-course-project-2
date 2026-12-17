package io.github.iy88.project2.material.messaging;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.core.async.consumer.ConsumerReceiptStore;
import io.github.iy88.project2.core.async.consumer.DeliveryDisposition;
import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageEnvelopeCodec;
import io.github.iy88.project2.core.async.message.MessageKind;
import io.github.iy88.project2.core.async.outbox.OutboxStore;
import io.github.iy88.project2.core.async.outbox.OutboxRoute;
import io.github.iy88.project2.core.async.runtime.AsyncRuntimeState;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.core.async.transaction.TransactionRunner;
import io.github.iy88.project2.material.extraction.MaterialExtractions;
import io.github.iy88.project2.material.tasks.MaterialTasks;
import io.github.iy88.project2.material.upload.MaterialCleanups;
import io.github.iy88.project2.material.upload.MaterialObjectEntity;
import io.github.iy88.project2.rabbitmq.ReceivedMessage;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.mock.env.MockEnvironment;

/** Material task consumption: envelope validation, idempotent receipts and cleanup. */
class MaterialMessagingTest {
    private static final Instant NOW = Instant.parse("2026-12-11T04:25:00Z");
    private static final UUID EPOCH = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private final OutboxStore outbox = mock(OutboxStore.class);
    private final RuntimeStateStore runtime = mock(RuntimeStateStore.class);
    private final ConsumerReceiptStore receipts = mock(ConsumerReceiptStore.class);
    private final MaterialExtractions extractions = mock(MaterialExtractions.class);
    private final MaterialCleanups cleanups = mock(MaterialCleanups.class);
    private final MessageEnvelopeCodec codec = new MessageEnvelopeCodec();
    private MaterialMessaging messaging;

    @BeforeEach
    void setup() {
        TransactionRunner transactions = new TransactionRunner() {
            @Override
            public <T> T inTransaction(Supplier<T> work) {
                return work.get();
            }
        };
        when(runtime.current()).thenReturn(Optional.of(
                new AsyncRuntimeState(AsyncRuntimeState.GateState.OPEN, EPOCH, "v1")));
        when(receipts.claim(any(), any())).thenReturn(true);
        messaging = new MaterialMessaging(outbox, runtime, receipts, transactions, extractions, cleanups,
                Clock.fixed(NOW, ZoneOffset.UTC), mock(CachingConnectionFactory.class),
                mock(CachingConnectionFactory.class), Duration.ofSeconds(3),
                new MaterialMessaging.Limits(20, 1, 1, 1, 1), mock(javax.sql.DataSource.class));
    }

    @Test
    void extractionIsConsumedOnceForTheCurrentAttempt() {
        UUID versionId = UUID.randomUUID();
        MessageEnvelope envelope = new MessageEnvelope(UUID.randomUUID(), EPOCH, MessageKind.TASK, "1",
                MaterialTasks.PRODUCER, MaterialTasks.EXTRACTION_TYPE, versionId, 1, versionId,
                MaterialTasks.EXCHANGE, MaterialTasks.EXTRACT_ROUTING_KEY, 2, versionId + ":1", null, null);

        DeliveryDisposition disposition = messaging.processExtraction(received(envelope));

        assertEquals(DeliveryDisposition.PROCESSED, disposition);
        verify(extractions).run(versionId, 1, NOW);
        verify(receipts).complete(any());
    }

    @Test
    void aDuplicateReceiptDoesNotRunExtractionAgain() {
        UUID versionId = UUID.randomUUID();
        when(receipts.claim(any(), any())).thenReturn(false);
        MessageEnvelope envelope = new MessageEnvelope(UUID.randomUUID(), EPOCH, MessageKind.TASK, "1",
                MaterialTasks.PRODUCER, MaterialTasks.EXTRACTION_TYPE, versionId, 1, versionId,
                MaterialTasks.EXCHANGE, MaterialTasks.EXTRACT_ROUTING_KEY, 1, versionId + ":0", null, null);

        DeliveryDisposition disposition = messaging.processExtraction(received(envelope));

        assertEquals(DeliveryDisposition.DUPLICATE, disposition);
        verify(extractions, never()).run(any(), anyInt(), any());
    }

    @Test
    void aMalformedEnvelopeOrMismatchedMessageIdIsStale() {
        UUID versionId = UUID.randomUUID();
        MessageEnvelope malformed = new MessageEnvelope(UUID.randomUUID(), EPOCH, MessageKind.TASK, "1",
                MaterialTasks.PRODUCER, MaterialTasks.EXTRACTION_TYPE, versionId, 1, versionId,
                MaterialTasks.EXCHANGE, MaterialTasks.EXTRACT_ROUTING_KEY, 1, "not-a-reference", null, null);
        assertEquals(DeliveryDisposition.STALE, messaging.processExtraction(received(malformed)));

        MessageEnvelope valid = new MessageEnvelope(UUID.randomUUID(), EPOCH, MessageKind.TASK, "1",
                MaterialTasks.PRODUCER, MaterialTasks.EXTRACTION_TYPE, versionId, 1, versionId,
                MaterialTasks.EXCHANGE, MaterialTasks.EXTRACT_ROUTING_KEY, 1, versionId + ":0", null, null);
        ReceivedMessage wrongId = new ReceivedMessage(UUID.randomUUID(), false, codec.encode(valid));
        assertEquals(DeliveryDisposition.STALE, messaging.processExtraction(wrongId));
        verify(extractions, never()).run(any(), anyInt(), any());
    }

    @Test
    void cleanupDeletesTheStoredObjectOnlyWhileItIsPending() throws Exception {
        UUID objectId = UUID.randomUUID();
        MaterialObjectEntity object = new MaterialObjectEntity(objectId, "project2/dev/material/original/object",
                "application/pdf", NOW);
        object.cleanupPending();
        when(cleanups.find(objectId)).thenReturn(Optional.of(object));
        MessageEnvelope envelope = new MessageEnvelope(UUID.randomUUID(), EPOCH, MessageKind.TASK, "1",
                MaterialTasks.PRODUCER, MaterialTasks.CLEANUP_TYPE, objectId, 1, objectId,
                MaterialTasks.EXCHANGE, MaterialTasks.CLEANUP_ROUTING_KEY, 1,
                objectId + ":project2/dev/material/original/object", null, null);

        DeliveryDisposition disposition = messaging.processCleanup(received(envelope));

        assertEquals(DeliveryDisposition.PROCESSED, disposition);
        verify(cleanups).delete(object);
        verify(cleanups).markDeleted(objectId);
    }

    @Test
    void publishesOnlyTheOwnedRoutesIncludingIndexWriteAndCleanup() {
        when(outbox.nextPendingAt(eq(EPOCH), any(OutboxRoute.class))).thenReturn(Optional.of(NOW));
        when(outbox.due(eq(EPOCH), any(OutboxRoute.class), anyInt(), eq(NOW))).thenReturn(List.of());

        messaging.publishDue();

        verify(outbox).due(EPOCH, MaterialTasks.EXTRACT_ROUTE, 20, NOW);
        verify(outbox).due(EPOCH, MaterialTasks.CLEANUP_ROUTE, 20, NOW);
        verify(outbox).due(EPOCH, MaterialTasks.INDEX_WRITE_ROUTE, 20, NOW);
        verify(outbox).due(EPOCH, MaterialTasks.INDEX_CLEANUP_ROUTE, 20, NOW);
        verify(outbox, never()).due(eq(EPOCH), eq(new OutboxRoute(
                io.github.iy88.project2.contracts.course.IndexMessageCodec.DESTINATION,
                io.github.iy88.project2.contracts.course.IndexMessageCodec.COURSE_ROUTING_KEY)),
                anyInt(), eq(NOW));
    }

    @Test
    void configurationRequiresRabbitBrokerSettings() {
        var configuration = new MaterialMessagingConfiguration();
        assertThrows(IllegalStateException.class, () -> configuration.materialMessaging(outbox, runtime, receipts,
                mock(TransactionRunner.class), extractions, cleanups, Clock.systemUTC(), new MockEnvironment(),
                mock(javax.sql.DataSource.class)));
    }

    private ReceivedMessage received(MessageEnvelope envelope) {
        return new ReceivedMessage(envelope.messageId(), false, codec.encode(envelope));
    }
}
