package io.github.iy88.project2.material.messaging;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.core.async.consumer.ConsumerReceiptStore;
import io.github.iy88.project2.core.async.consumer.DeliveryDisposition;
import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageEnvelopeCodec;
import io.github.iy88.project2.core.async.message.MessageKind;
import io.github.iy88.project2.core.async.runtime.AsyncRuntimeState;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.core.async.transaction.TransactionRunner;
import io.github.iy88.project2.material.extraction.MaterialExtractions;
import io.github.iy88.project2.material.tasks.MaterialTasks;
import io.github.iy88.project2.material.upload.MaterialCleanups;
import io.github.iy88.project2.rabbitmq.ReceivedMessage;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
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
        messaging = new MaterialMessaging(runtime, receipts, transactions, extractions, cleanups,
                Clock.fixed(NOW, ZoneOffset.UTC), mock(CachingConnectionFactory.class),
                new MaterialMessaging.Limits(1, 1, 1, 1));
    }

    @Test
    void extractionIsConsumedOnceForTheCurrentAttempt() {
        UUID versionId = UUID.randomUUID();
        MessageEnvelope envelope = new MessageEnvelope(UUID.randomUUID(), EPOCH, MessageKind.TASK, "1",
                MaterialTasks.PRODUCER, MaterialTasks.EXTRACTION_TYPE, versionId, 1, versionId,
                MaterialTasks.EXCHANGE, MaterialTasks.EXTRACT_ROUTING_KEY, 2, versionId + ":1", null, null);

        when(extractions.run(versionId, 1, EPOCH, NOW)).thenReturn(true);

        DeliveryDisposition disposition = messaging.processExtraction(received(envelope));

        assertEquals(DeliveryDisposition.PROCESSED, disposition);
        verify(extractions).run(versionId, 1, EPOCH, NOW);
        verify(receipts).complete(any());
    }

    @Test
    void aRunningAttemptDefersDeliveryWithoutCompletingItsReceipt() {
        UUID versionId = UUID.randomUUID();
        MessageEnvelope envelope = new MessageEnvelope(UUID.randomUUID(), EPOCH, MessageKind.TASK, "1",
                MaterialTasks.PRODUCER, MaterialTasks.EXTRACTION_TYPE, versionId, 1, versionId,
                MaterialTasks.EXCHANGE, MaterialTasks.EXTRACT_ROUTING_KEY, 1, versionId + ":0", null, null);

        assertEquals(DeliveryDisposition.DEFERRED, messaging.processExtraction(received(envelope)));
        verify(extractions).run(versionId, 0, EPOCH, NOW);
        verify(receipts, never()).claim(any(), any());
    }

    @Test
    void aDuplicateReceiptDoesNotRunExtractionAgain() {
        UUID versionId = UUID.randomUUID();
        when(receipts.completed(any())).thenReturn(true);
        MessageEnvelope envelope = new MessageEnvelope(UUID.randomUUID(), EPOCH, MessageKind.TASK, "1",
                MaterialTasks.PRODUCER, MaterialTasks.EXTRACTION_TYPE, versionId, 1, versionId,
                MaterialTasks.EXCHANGE, MaterialTasks.EXTRACT_ROUTING_KEY, 1, versionId + ":0", null, null);

        DeliveryDisposition disposition = messaging.processExtraction(received(envelope));

        assertEquals(DeliveryDisposition.DUPLICATE, disposition);
        verify(extractions, never()).run(any(), anyInt(), any(), any());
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
        verify(extractions, never()).run(any(), anyInt(), any(), any());
    }

    @Test
    void cleanupDeletesTheStoredObjectOnlyAfterClaimingIt() throws Exception {
        UUID objectId = UUID.randomUUID();
        String objectKey = "project2/dev/material/original/object";
        var deletion = new MaterialCleanups.Deletion(objectId, objectKey, false, false);
        when(cleanups.claim(objectId, objectKey, NOW)).thenReturn(Optional.of(deletion));
        MessageEnvelope envelope = new MessageEnvelope(UUID.randomUUID(), EPOCH, MessageKind.TASK, "1",
                MaterialTasks.PRODUCER, MaterialTasks.CLEANUP_TYPE, objectId, 1, objectId,
                MaterialTasks.EXCHANGE, MaterialTasks.CLEANUP_ROUTING_KEY, 1,
                objectId + ":" + objectKey, null, null);

        DeliveryDisposition disposition = messaging.processCleanup(received(envelope));

        assertEquals(DeliveryDisposition.PROCESSED, disposition);
        verify(cleanups).delete(deletion);
        verify(cleanups).markDeleted(deletion, NOW);
    }

    @Test
    void configurationRequiresRabbitConsumerSettings() {
        var configuration = new MaterialMessagingConfiguration();
        assertThrows(IllegalStateException.class, () -> configuration.materialMessaging(runtime, receipts,
                mock(TransactionRunner.class), extractions, cleanups, Clock.systemUTC(), new MockEnvironment()));
    }

    private ReceivedMessage received(MessageEnvelope envelope) {
        return new ReceivedMessage(envelope.messageId(), false, codec.encode(envelope));
    }
}
