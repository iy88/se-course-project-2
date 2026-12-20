package io.github.iy88.project2.account.profile;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.iy88.project2.account.testsupport.AbstractAccountRabbitIT;
import io.github.iy88.project2.account.testsupport.SessionTestFixture;
import io.github.iy88.project2.core.async.message.MessageEnvelopeCodec;
import io.github.iy88.project2.core.async.outbox.OutboxPublisher;
import io.github.iy88.project2.rabbitmq.OutboxRabbitTransport;
import io.github.iy88.project2.rabbitmq.RabbitPublisher;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.jdbc.core.JdbcTemplate;

/** Real RabbitMQ delivery for account.avatar-cleanup with a local OSS substitute and isolated state. */
@EnabledIfSystemProperty(named = "it.testRabbitPort", matches = "[0-9]+")
@EnabledIfSystemProperty(named = "it.dbInitEnvFile", matches = ".+")
@EnabledIfSystemProperty(named = "it.envFile", matches = ".+")
class AccountAvatarRabbitIT extends AbstractAccountRabbitIT {

    @Test
    void validCleanupIsAcknowledgedAndDuplicateDeliveryDeletesObjectOnce() throws Exception {
        var storage = new RecordingStorage();
        try (var fixture = SessionTestFixture.accountLifecycle(storage)) {
            var jdbc = fixture.jdbc();
            var tasks = fixture.bean(AccountAvatarCleanupTasks.class);
            var cleanup = fixture.bean(AccountAvatarCleanup.class);
            var cleanupId = UUID.randomUUID();
            var objectKey = "account/avatar/processed/" + UUID.randomUUID() + ".png";
            jdbc.update("""
                    INSERT INTO public.account_avatar_cleanup (id, object_key, available_at)
                    VALUES (?, ?, ?)
                    """, cleanupId, objectKey, Timestamp.from(Instant.now().minusSeconds(60)));
            cleanup.cleanupOne();

            var probe = rabbitClient();
            declareTopology(probe, AccountAvatarCleanupTasks.EXCHANGE, AccountAvatarCleanupTasks.QUEUE,
                    AccountAvatarCleanupTasks.ROUTING_KEY);
            var consumeConnection = new CachingConnectionFactory(probe);
            var publishConnection = publisherConnection(probe);
            var codec = new MessageEnvelopeCodec();
            var publisher = new RabbitPublisher(publishConnection);
            var outboxPublisher = new OutboxPublisher(tasks.store(),
                    new OutboxRabbitTransport(publisher, Duration.ofSeconds(5)), codec);
            try (var messaging = new AccountAvatarMessaging(tasks, cleanup, consumeConnection,
                    AccountAvatarMessaging.Limits.defaults())) {
                messaging.start();
                await("avatar consumer subscribed", () -> Boolean.TRUE.equals(
                        messaging.queueSubscriptions().get(AccountAvatarCleanupTasks.QUEUE)));
                var epoch = tasks.openEpoch().orElseThrow();
                publishOne(outboxPublisher, epoch, AccountAvatarCleanupTasks.ROUTE, Instant.now());
                assertThat(outboxState(jdbc, cleanupId, 1)).isEqualTo("CONFIRMED");

                await("avatar cleanup side effect", () -> storage.deletes(objectKey) == 1
                        && rowCount(jdbc, cleanupId) == 0);
                var envelope = outboxEnvelope(jdbc, cleanupId, 1);
                await("avatar acknowledgement", () -> probe.acknowledgements(envelope.messageId()) == 1);
                assertThat(storage.deletes(objectKey)).isOne();

                assertThat(publisher.publish(AccountAvatarCleanupTasks.EXCHANGE,
                        AccountAvatarCleanupTasks.ROUTING_KEY, envelope.messageId(), codec.encode(envelope),
                        Duration.ofSeconds(5))).isEqualTo(RabbitPublisher.Outcome.CONFIRMED);
                await("duplicate avatar acknowledgement",
                        () -> probe.acknowledgements(envelope.messageId()) == 2);
                assertThat(storage.deletes(objectKey)).isOne();
                assertThat(rowCount(jdbc, cleanupId)).isZero();
            } finally {
                publishConnection.destroy();
            }
        }
    }

    private static int rowCount(JdbcTemplate jdbc, UUID cleanupId) {
        Integer count = jdbc.queryForObject(
                "SELECT count(*) FROM public.account_avatar_cleanup WHERE id = ?", Integer.class, cleanupId);
        return count == null ? 0 : count;
    }

    private static final class RecordingStorage implements AccountAvatarStorage {
        private final Map<String, AtomicInteger> deletes = new ConcurrentHashMap<>();

        @Override
        public SignedUpload signUpload(String objectKey, String mediaType, int sizeBytes, Instant expiresAt) {
            throw new AssertionError("Avatar test must not sign an OSS upload");
        }

        @Override
        public String signRead(String objectKey, Instant expiresAt) {
            throw new AssertionError("Avatar test must not sign an OSS read");
        }

        @Override
        public byte[] readBounded(String objectKey, int readLimit) {
            throw new AssertionError("Avatar test must not read OSS");
        }

        @Override
        public void putPng(String objectKey, byte[] content) {
            throw new AssertionError("Avatar test must not write OSS");
        }

        @Override
        public void delete(String objectKey) {
            deletes.computeIfAbsent(objectKey, key -> new AtomicInteger()).incrementAndGet();
        }

        int deletes(String objectKey) {
            AtomicInteger count = deletes.get(objectKey);
            return count == null ? 0 : count.get();
        }
    }
}
