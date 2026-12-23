package io.github.iy88.project2.statistics.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import com.rabbitmq.client.AMQP;
import com.rabbitmq.client.Channel;
import com.rabbitmq.client.ConnectionFactory;
import io.github.iy88.project2.contracts.course.LearningPorts;
import io.github.iy88.project2.core.async.consumer.ConsumerReceiptKey;
import io.github.iy88.project2.core.async.consumer.ConsumerReceiptStore;
import io.github.iy88.project2.core.async.consumer.DeliveryDisposition;
import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageEnvelopeCodec;
import io.github.iy88.project2.core.async.message.MessageKind;
import io.github.iy88.project2.notification.runtime.NotificationDatabaseFixture;
import io.github.iy88.project2.postgresql.JpaConsumerReceiptStore;
import io.github.iy88.project2.postgresql.JpaRuntimeStateStore;
import io.github.iy88.project2.postgresql.SpringTransactionRunner;
import io.github.iy88.project2.qa.QaActivityReader;
import io.github.iy88.project2.rabbitmq.ReceivedMessage;
import io.github.iy88.project2.statistics.LearningStatistics;
import io.github.iy88.project2.statistics.QuestionActivityPort;
import io.github.iy88.project2.statistics.QuestionActivityProjector;

import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.MapPropertySource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@EnabledIfSystemProperty(named = "it.dbInitEnvFile", matches = ".+")
class QuestionActivityMessagingIT {
    private static final int SHARD = 0;
    private static final int SHARDS = 1;
    private static final String EXCHANGE = QuestionActivityMessaging.EXCHANGE;
    private static final String ROUTE = QuestionActivityMessaging.routingKey(SHARD);
    private static final String QUEUE = QuestionActivityMessaging.queueName(SHARD);

    static boolean rabbitConfigured() {
        return System.getProperty("it.testRabbitPort") != null || System.getenv("QUESTION_TEST_RABBIT_PORT") != null;
    }

    private static ConnectionFactory isolatedBroker() {
        var client = new ConnectionFactory();
        client.setHost("127.0.0.1");
        client.setAutomaticRecoveryEnabled(false);
        String port = System.getenv("QUESTION_TEST_RABBIT_PORT");
        if (port == null) {
            client.setPort(Integer.getInteger("it.testRabbitPort"));
        } else {
            client.setPort(Integer.parseInt(port));
            client.setUsername(Objects.requireNonNull(System.getenv("QUESTION_TEST_RABBIT_USERNAME")));
            client.setPassword(Objects.requireNonNull(System.getenv("QUESTION_TEST_RABBIT_PASSWORD")));
        }
        return client;
    }

    @Test
    @EnabledIf("rabbitConfigured")
    void rabbitListenerCommitsBeforeAckAndDeduplicatesRepublishedAsk() throws Exception {
        NotificationDatabaseFixture.withIsolatedDatabase("question_rabbit_", (source, epoch) -> {
            var jdbc = new JdbcTemplate(source);
            var seeded = seedAsk(jdbc, "STUDENT", true, UUID.randomUUID(),
                    Instant.parse("2026-10-05T11:00:00Z"));
            var client = isolatedBroker();
            try (var connection = client.newConnection(); var channel = connection.createChannel()) {
                channel.exchangeDeclare(EXCHANGE, "topic", true);
                channel.queueDeclare(QUEUE, true, false, false, Map.of("x-queue-type", "quorum",
                        "x-quorum-initial-group-size", 1, "x-single-active-consumer", true));
                channel.queueBind(QUEUE, EXCHANGE, ROUTE);
                channel.confirmSelect();
                assertThat(queueMessageCount(channel)).isZero();
                try (var context = context(source)) {
                    var receipts = new InterruptingReceiptStore(context.getBean(JpaConsumerReceiptStore.class));
                    var consumerFactory = new CachingConnectionFactory(client);
                    try (var messaging = messaging(context, receipts, consumerFactory)) {
                        messaging.start();
                        await("question activity consumer subscribed",
                                () -> Boolean.TRUE.equals(messaging.queueSubscriptions().get(QUEUE)));
                        assertRabbitReplay(channel, jdbc, epoch, seeded, context.getBean(LearningStatistics.class),
                                receipts, messaging, consumerFactory);
                    }
                }
                await("processed deliveries acknowledged", () -> queueMessageCount(channel) == 0);
                channel.queueDelete(QUEUE);
            }
        });
    }

    private static void assertRabbitReplay(Channel channel, JdbcTemplate jdbc, UUID epoch, SeededAsk ask,
            LearningStatistics statistics, InterruptingReceiptStore receipts, QuestionActivityMessaging messaging,
            CachingConnectionFactory consumerFactory) throws Exception {
        assertThat(statistics.overview(ask.occurredAt(), ask.occurredAt().plusSeconds(1)).questionCount()).isZero();

        // The first delivery commits the projection and then fails before the receipt commits. Both rows
        // roll back and the broker redelivers the same committed activity through the real reader bridge.
        publish(channel, message(epoch, ask.sessionId(), ask.eventId(), false));
        await("redelivered claim entered after rollback", () -> receipts.redeliveredClaimEntered.getCount() == 0);
        assertThat(projections(jdbc, ask.eventId())).isZero();
        assertThat(totalReceipts(jdbc, ask.eventId())).isZero();
        assertThat(statistics.overview(ask.occurredAt(), ask.occurredAt().plusSeconds(1)).questionCount()).isZero();
        receipts.releaseRedeliveredClaim.countDown();
        await("question activity committed after redelivery",
                () -> completedReceipts(jdbc, ask.eventId()) == 1 && projections(jdbc, ask.eventId()) == 1);
        assertThat(projections(jdbc, ask.eventId())).isOne();
        assertThat(totalReceipts(jdbc, ask.eventId())).isOne();
        assertThat(statistics.overview(ask.occurredAt(), ask.occurredAt().plusSeconds(1)).questionCount()).isOne();
        assertThat(receipts.claimAttempts.get()).isEqualTo(2);

        // Republishing the same event ID is acknowledged as a duplicate without inserting a second projection.
        publish(channel, message(epoch, ask.sessionId(), ask.eventId(), true));
        await("duplicate delivery acknowledged", () -> receipts.claimAttempts.get() == 3
                && queueMessageCount(channel) == 0);
        assertThat(projections(jdbc, ask.eventId())).isOne();
        assertThat(completedReceipts(jdbc, ask.eventId())).isOne();
        assertThat(statistics.overview(ask.occurredAt(), ask.occurredAt().plusSeconds(1)).questionCount()).isOne();

        consumerFactory.resetConnection();
        await("lost subscription is unready",
                () -> !Boolean.TRUE.equals(messaging.queueSubscriptions().get(QUEUE)));
        await("consumer resubscribed", () -> Boolean.TRUE.equals(messaging.queueSubscriptions().get(QUEUE)));
    }

    private static void publish(Channel channel, ReceivedMessage message) throws Exception {
        var properties = new AMQP.BasicProperties.Builder().messageId(message.messageId().toString())
                .contentType("application/json").deliveryMode(2).build();
        channel.basicPublish(EXCHANGE, ROUTE, true, properties, message.body());
        channel.waitForConfirmsOrDie(5000);
    }

    @Test
    void realQaReaderBridgeRollsBackThenCommitsOnceAndFiltersStudentEligibility() throws Exception {
        NotificationDatabaseFixture.withIsolatedDatabase("question_receipt_", (source, epoch) -> {
            var jdbc = new JdbcTemplate(source);
            var now = Instant.parse("2026-10-05T11:00:00Z");
            var student = seedAsk(jdbc, "STUDENT", true, UUID.randomUUID(), now);
            try (var context = context(source)) {
                var statistics = context.getBean(LearningStatistics.class);
                var receipts = new InterruptingReceiptStore(context.getBean(JpaConsumerReceiptStore.class));
                receipts.releaseRedeliveredClaim.countDown();
                try (var messaging = messaging(context, receipts, new CachingConnectionFactory())) {
                    assertThat(messaging.process(message(epoch, student.sessionId(), student.eventId(), false), SHARD))
                            .isEqualTo(DeliveryDisposition.DEFERRED);
                    assertThat(totalReceipts(jdbc, student.eventId())).isZero();
                    assertThat(projections(jdbc, student.eventId())).isZero();
                    assertThat(statistics.overview(now, now.plusSeconds(1)).questionCount()).isZero();

                    assertThat(messaging.process(message(epoch, student.sessionId(), student.eventId(), false), SHARD))
                            .isEqualTo(DeliveryDisposition.PROCESSED);
                    assertThat(jdbc.queryForObject("SELECT receipt_state FROM public.event_consumer_receipt"
                            + " WHERE event_or_task_id = ?", String.class, student.eventId()))
                            .isEqualTo("COMPLETED");
                    assertThat(projections(jdbc, student.eventId())).isOne();
                    assertThat(statistics.overview(now, now.plusSeconds(1)).questionCount()).isOne();

                    assertThat(messaging.process(message(epoch, student.sessionId(), student.eventId(), true), SHARD))
                            .isEqualTo(DeliveryDisposition.DUPLICATE);
                    assertThat(projections(jdbc, student.eventId())).isOne();
                    assertThat(statistics.overview(now, now.plusSeconds(1)).questionCount()).isOne();

                    var wrongEpoch = seedAsk(jdbc, "STUDENT", true, UUID.randomUUID(), now);
                    assertThat(messaging.process(message(UUID.randomUUID(), wrongEpoch.sessionId(),
                            wrongEpoch.eventId(), false), SHARD)).isEqualTo(DeliveryDisposition.STALE);
                    assertThat(totalReceipts(jdbc, wrongEpoch.eventId())).isZero();
                    assertThat(projections(jdbc, wrongEpoch.eventId())).isZero();
                    assertThat(statistics.overview(now, now.plusSeconds(1)).questionCount()).isOne();

                    var wrongSource = seedAsk(jdbc, "STUDENT", true, UUID.randomUUID(), now);
                    assertThat(messaging.process(message(epoch, UUID.randomUUID(), wrongSource.eventId(), false), SHARD))
                            .isEqualTo(DeliveryDisposition.DEFERRED);
                    assertThat(totalReceipts(jdbc, wrongSource.eventId())).isZero();
                    assertThat(projections(jdbc, wrongSource.eventId())).isZero();
                    assertThat(statistics.overview(now, now.plusSeconds(1)).questionCount()).isOne();

                    for (var ineligible : java.util.List.of(
                            seedAsk(jdbc, "TEACHER", false, UUID.randomUUID(), now),
                            seedAsk(jdbc, "ADMIN", false, UUID.randomUUID(), now),
                            seedAsk(jdbc, "PENDING_TEACHER", false, UUID.randomUUID(), now),
                            seedAsk(jdbc, "STUDENT", false, UUID.randomUUID(), now),
                            seedAsk(jdbc, "TEACHER", true, UUID.randomUUID(), now))) {
                        assertThat(messaging.process(message(epoch, ineligible.sessionId(), ineligible.eventId(), false),
                                SHARD)).isEqualTo(DeliveryDisposition.PROCESSED);
                        assertThat(completedReceipts(jdbc, ineligible.eventId())).isOne();
                        assertThat(projections(jdbc, ineligible.eventId())).isZero();
                    }
                    assertThat(statistics.overview(now, now.plusSeconds(1)).questionCount()).isOne();
                }
            }
        });
    }

    private static QuestionActivityMessaging messaging(AnnotationConfigApplicationContext context,
            ConsumerReceiptStore receipts, CachingConnectionFactory connection) {
        return new QuestionActivityMessaging(context.getBean(JpaRuntimeStateStore.class), receipts,
                context.getBean(SpringTransactionRunner.class), context.getBean(QuestionActivityPort.class),
                context.getBean(QuestionActivityProjector.class), Clock.systemUTC(), connection, SHARDS,
                new QuestionActivityMessaging.Limits(1, 1));
    }

    private static int totalReceipts(JdbcTemplate jdbc, UUID event) {
        Integer count = jdbc.queryForObject("""
                SELECT count(*) FROM public.event_consumer_receipt
                WHERE event_or_task_id = ? AND consumer_name = ? AND scope_key = ?
                """, Integer.class, event, QuestionActivityMessaging.CONSUMER_NAME,
                QuestionActivityMessaging.SCOPE_KEY);
        return count == null ? 0 : count;
    }

    private static int completedReceipts(JdbcTemplate jdbc, UUID event) {
        Integer count = jdbc.queryForObject("""
                SELECT count(*) FROM public.event_consumer_receipt
                WHERE event_or_task_id = ? AND consumer_name = ? AND scope_key = ?
                  AND receipt_state = 'COMPLETED'
                """, Integer.class, event, QuestionActivityMessaging.CONSUMER_NAME,
                QuestionActivityMessaging.SCOPE_KEY);
        return count == null ? 0 : count;
    }

    private static int projections(JdbcTemplate jdbc, UUID event) {
        Integer count = jdbc.queryForObject(
                "SELECT count(*) FROM public.student_question_projection WHERE event_id = ?", Integer.class, event);
        return count == null ? 0 : count;
    }

    private static int queueMessageCount(Channel channel) {
        try {
            return channel.queueDeclarePassive(QUEUE).getMessageCount();
        } catch (IOException failure) {
            return -1;
        }
    }

    private static ReceivedMessage message(UUID epoch, UUID session, UUID event, boolean replay) {
        var envelope = new MessageEnvelope(UUID.randomUUID(), epoch, MessageKind.EVENT, "1", "qa",
                "qa.question-activity", session, 1, event, EXCHANGE, ROUTE, 1, event.toString(), null, null);
        return new ReceivedMessage(envelope.messageId(), replay, new MessageEnvelopeCodec().encode(envelope));
    }

    private static void await(String description, BooleanSupplier condition) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            try {
                Thread.sleep(25);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Interrupted while waiting for " + description, interrupted);
            }
        }
        throw new AssertionError("Timed out waiting for " + description);
    }

    private static AnnotationConfigApplicationContext context(PGSimpleDataSource source) {
        var context = new AnnotationConfigApplicationContext();
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("question-it", Map.of(
                "spring.flyway.enabled", "false", "spring.jpa.hibernate.ddl-auto", "none",
                "APP_ROLE", "worker")));
        context.registerBean(PGSimpleDataSource.class, () -> source);
        context.registerBean(Clock.class, Clock::systemUTC);
        context.registerBean(LearningPorts.MaterialRecordTitles.class, () -> (viewer, materials) -> Map.of());
        context.register(ConfigurationForTest.class, JpaRuntimeStateStore.class, JpaConsumerReceiptStore.class,
                SpringTransactionRunner.class, QuestionActivityProjector.class, LearningStatistics.class,
                QaActivityReader.class, QuestionActivityBridgeConfiguration.class);
        context.refresh();
        return context;
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @EntityScan(basePackageClasses = {LearningStatistics.class, JpaRuntimeStateStore.class, QaActivityReader.class})
    @ComponentScan(basePackageClasses = {LearningStatistics.class, QaActivityReader.class}, useDefaultFilters = false,
            includeFilters = @ComponentScan.Filter(Repository.class))
    static class ConfigurationForTest {
    }

    private record SeededAsk(UUID eventId, UUID sessionId, UUID questionId, UUID questionVersionId,
            Instant occurredAt) {
    }

    private static SeededAsk seedAsk(JdbcTemplate jdbc, String role, boolean countsAsStudent, UUID actorId,
            Instant occurredAt) {
        UUID eventId = UUID.randomUUID();
        UUID sessionId = UUID.randomUUID();
        UUID questionId = UUID.randomUUID();
        UUID questionVersionId = UUID.randomUUID();
        var at = OffsetDateTime.ofInstant(occurredAt, ZoneOffset.UTC);
        jdbc.update("""
                INSERT INTO public.qa_session (id, owner_id, origin_type, origin_snapshot, last_activity_at)
                VALUES (?, ?, 'DIRECT', jsonb_build_object('type','DIRECT','titleSnapshots','{}'::jsonb), ?)
                """, sessionId, actorId, at);
        jdbc.update("""
                INSERT INTO public.qa_question_version
                    (id, session_id, question_id, version_no, prompt_markdown, created_at)
                VALUES (?, ?, ?, 1, 'synthetic question', ?)
                """, questionVersionId, sessionId, questionId, at);
        jdbc.update("""
                INSERT INTO public.qa_question_activity
                    (event_id, actor_id, actor_role_snapshot, counts_as_student, session_id,
                     question_id, question_version_id, occurred_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """, eventId, actorId, role, countsAsStudent, sessionId, questionId, questionVersionId, at);
        return new SeededAsk(eventId, sessionId, questionId, questionVersionId, occurredAt);
    }

    private static final class InterruptingReceiptStore implements ConsumerReceiptStore {
        private final ConsumerReceiptStore delegate;
        private final AtomicBoolean failNextCompletion = new AtomicBoolean(true);
        private final AtomicInteger claimAttempts = new AtomicInteger();
        private final CountDownLatch redeliveredClaimEntered = new CountDownLatch(1);
        private final CountDownLatch releaseRedeliveredClaim = new CountDownLatch(1);

        private InterruptingReceiptStore(ConsumerReceiptStore delegate) {
            this.delegate = delegate;
        }

        @Override
        public boolean claim(ConsumerReceiptKey key, Instant claimedAt) {
            if (claimAttempts.incrementAndGet() == 2) {
                redeliveredClaimEntered.countDown();
                try {
                    if (!releaseRedeliveredClaim.await(20, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("Timed out waiting for the redelivered claim");
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("Interrupted while waiting for the redelivered claim", interrupted);
                }
            }
            return delegate.claim(key, claimedAt);
        }

        @Override
        public void complete(ConsumerReceiptKey key) {
            if (failNextCompletion.getAndSet(false)) {
                throw new IllegalStateException("receipt completion interrupted before commit");
            }
            delegate.complete(key);
        }
    }
}
