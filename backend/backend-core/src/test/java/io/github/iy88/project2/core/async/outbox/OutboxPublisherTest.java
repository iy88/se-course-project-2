package io.github.iy88.project2.core.async.outbox;

import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageEnvelopeCodec;
import io.github.iy88.project2.core.async.message.MessageIntent;
import io.github.iy88.project2.core.async.message.MessageKind;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.Test;

class OutboxPublisherTest {

    @Test
    void confirmsOnlyTheMessageWithTheMatchingRecoveryEpoch() throws Exception {
        UUID epoch = UUID.randomUUID();
        var current = record(epoch);
        var stale = record(UUID.randomUUID());
        var store = new RecordingStore(List.of(current, stale));
        var published = new ArrayList<UUID>();
        var publisher = new OutboxPublisher(store, (envelope, body) -> {
            published.add(envelope.messageId());
            return PublishOutcome.CONFIRMED;
        }, new MessageEnvelopeCodec());

        var result = publisher.publishDue(epoch, 10, Instant.now());

        assertEquals(new OutboxPublisher.BatchResult(1, 0), result);
        assertEquals(List.of(current.envelope().messageId()), published);
        assertTrue(store.confirmed.contains(current.envelope().messageId()));
    }

    @Test
    void delaysFailuresForAnotherPublishAttempt() throws Exception {
        UUID epoch = UUID.randomUUID();
        var record = record(epoch);
        var store = new RecordingStore(List.of(record));
        var publisher = new OutboxPublisher(store, (envelope, body) -> PublishOutcome.UNROUTABLE,
                new MessageEnvelopeCodec());
        Instant now = Instant.parse("2026-12-06T08:00:00Z");

        var result = publisher.publishDue(epoch, 10, now);

        assertEquals(new OutboxPublisher.BatchResult(0, 1), result);
        assertEquals(now.plusSeconds(1), store.nextPublishAt);
        assertEquals("UNROUTABLE", store.errorCode);
    }

    @Test
    void publishesOnlyTheRequestedRouteAndLeavesOtherDestinationsUntouched() throws Exception {
        UUID epoch = UUID.randomUUID();
        var route = new OutboxRoute("project2.task", "account.email-verification");
        var matching = record(epoch, route.destination(), route.routingKey());
        var other = record(epoch, "identity.changed.course", "identity.changed.course.0");
        var store = new RecordingStore(List.of(other, matching));
        var published = new ArrayList<UUID>();
        var publisher = new OutboxPublisher(store, (envelope, body) -> {
            published.add(envelope.messageId());
            return PublishOutcome.CONFIRMED;
        }, new MessageEnvelopeCodec());

        var result = publisher.publishDue(epoch, route, 1, Instant.now());

        assertEquals(new OutboxPublisher.BatchResult(1, 0), result);
        assertEquals(List.of(matching.envelope().messageId()), published);
        assertTrue(store.confirmed.contains(matching.envelope().messageId()));
        assertFalse(store.confirmed.contains(other.envelope().messageId()));
    }

    private static OutboxRecord record(UUID epoch) {
        return record(epoch, "project2.event", "fixture.test.0");
    }

    private static OutboxRecord record(UUID epoch, String destination, String routingKey) {
        var envelope = new MessageEnvelope(UUID.randomUUID(), epoch, MessageKind.EVENT, "1", "test",
                "fixture", UUID.randomUUID(), 1, UUID.randomUUID(), destination,
                routingKey, 1, "fixture:" + UUID.randomUUID(), UUID.randomUUID(), null);
        return new OutboxRecord(envelope, 0);
    }

    private static final class RecordingStore implements OutboxStore {

        private final List<OutboxRecord> records;
        private final List<UUID> confirmed = new ArrayList<>();
        private Instant nextPublishAt;
        private String errorCode;

        private RecordingStore(List<OutboxRecord> records) {
            this.records = records;
        }

        @Override
        public UUID persist(MessageIntent intent) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<OutboxRecord> due(UUID recoveryEpoch, int limit, Instant now) {
            return records;
        }

        @Override
        public List<OutboxRecord> due(UUID recoveryEpoch, OutboxRoute route, int limit, Instant now) {
            return records.stream().filter(record -> route.destination().equals(record.envelope().destination())
                    && route.routingKey().equals(record.envelope().routingKey())).toList();
        }

        @Override
        public Optional<Instant> nextPendingAt(UUID recoveryEpoch, OutboxRoute route) {
            return Optional.empty();
        }

        @Override
        public boolean recordConfirmed(UUID messageId, UUID recoveryEpoch, Instant confirmedAt) {
            confirmed.add(messageId);
            return true;
        }

        @Override
        public boolean recordFailure(UUID messageId, UUID recoveryEpoch, String errorCode,
                Instant nextPublishAt) {
            this.errorCode = errorCode;
            this.nextPublishAt = nextPublishAt;
            return true;
        }
    }
}
