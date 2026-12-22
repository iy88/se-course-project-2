package io.github.iy88.project2.statistics.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.rabbitmq.client.AMQP;
import com.rabbitmq.client.Channel;
import com.rabbitmq.client.ConnectionFactory;
import io.github.iy88.project2.core.async.consumer.DeliveryDisposition;
import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageEnvelopeCodec;
import io.github.iy88.project2.core.async.message.MessageKind;
import io.github.iy88.project2.notification.runtime.NotificationDatabaseFixture;
import io.github.iy88.project2.postgresql.JpaConsumerReceiptStore;
import io.github.iy88.project2.postgresql.JpaRuntimeStateStore;
import io.github.iy88.project2.postgresql.SpringTransactionRunner;
import io.github.iy88.project2.rabbitmq.ReceivedMessage;
import io.github.iy88.project2.statistics.LearningStatistics;
import io.github.iy88.project2.statistics.QuestionActivityPort;
import io.github.iy88.project2.statistics.QuestionActivityProjector;

import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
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
            var client = isolatedBroker();
            try (var connection = client.newConnection(); var channel = connection.createChannel()) {
                channel.exchangeDeclare(EXCHANGE, "topic", true);
                channel.queueDeclare(QUEUE, true, false, false, Map.of("x-queue-type", "quorum",
                        "x-quorum-initial-group-size", 1, "x-single-active-consumer", true));
                channel.queueBind(QUEUE, EXCHANGE, ROUTE);
                channel.confirmSelect();
                assertThat(queueMessageCount(channel)).isZero();
                var facts = mock(QuestionActivityPort.class);
                try (var context = context(source, facts)) {
                    var consumerFactory = new CachingConnectionFactory(client);
                    try (var messaging = messaging(context, facts, consumerFactory)) {
                        messaging.start();
                        await("question activity consumer subscribed",
                                () -> Boolean.TRUE.equals(messaging.queueSubscriptions().get(QUEUE)));
                        assertRabbitReplay(channel, epoch, facts, new JdbcTemplate(source),
                                context.getBean(LearningStatistics.class), messaging, consumerFactory);
                    }
                }
                await("processed deliveries acknowledged", () -> queueMessageCount(channel) == 0);
                channel.queueDelete(QUEUE);
            }
        });
    }

    private static void assertRabbitReplay(Channel channel, UUID epoch, QuestionActivityPort facts, JdbcTemplate jdbc,
            LearningStatistics statistics, QuestionActivityMessaging messaging,
            CachingConnectionFactory consumerFactory) throws Exception {
        var now = Instant.parse("2026-10-05T11:00:00Z");
        var ask = new QuestionActivityPort.QuestionActivity(UUID.randomUUID(), UUID.randomUUID(), "STUDENT", true,
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), null, null, null, now);
        when(facts.read(ask.eventId())).thenThrow(new IllegalStateException("Unavailable")).thenReturn(ask);
        assertThat(statistics.overview(now, now.plusSeconds(1)).newQuestionCount()).isZero();

        // The first delivery fails after the claim and is requeued; the redelivery commits receipt and
        // projection in one transaction before the broker acknowledges the delivery.
        publish(channel, message(epoch, ask.sessionId(), ask.eventId(), false));
        await("question activity committed after redelivery",
                () -> completedReceipts(jdbc, ask.eventId()) == 1 && projections(jdbc, ask.eventId()) == 1);
        assertThat(projections(jdbc, ask.eventId())).isOne();
        assertThat(statistics.overview(now, now.plusSeconds(1)).newQuestionCount()).isOne();
        verify(facts, times(2)).read(ask.eventId());

        // The republished event is acknowledged as a duplicate without reading the fact again. The
        // single consumer with prefetch one only settles the sentinel after the duplicate is acknowledged.
        var sentinel = new QuestionActivityPort.QuestionActivity(UUID.randomUUID(), UUID.randomUUID(), "TEACHER",
                false, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), null, null, null, now);
        when(facts.read(sentinel.eventId())).thenReturn(sentinel);
        publish(channel, message(epoch, ask.sessionId(), ask.eventId(), true));
        publish(channel, message(epoch, sentinel.sessionId(), sentinel.eventId(), false));
        await("sentinel committed after the duplicate was acknowledged",
                () -> completedReceipts(jdbc, sentinel.eventId()) == 1);
        assertThat(projections(jdbc, ask.eventId())).isOne();
        assertThat(statistics.overview(now, now.plusSeconds(1)).newQuestionCount()).isOne();
        verify(facts, times(2)).read(ask.eventId());
        verify(facts, times(1)).read(sentinel.eventId());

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
    void unavailableFactRollsBackThenFirstAskCommitsOnceBeforeAcknowledgement() throws Exception {
        NotificationDatabaseFixture.withIsolatedDatabase("question_receipt_", (source, epoch) -> {
            UUID event = UUID.randomUUID();
            UUID session = UUID.randomUUID();
            var now = Instant.parse("2026-10-05T11:00:00Z");
            var ask = new QuestionActivityPort.QuestionActivity(event, UUID.randomUUID(), "STUDENT", true,
                    session, UUID.randomUUID(), UUID.randomUUID(), null, null, null, now);
            var facts = mock(QuestionActivityPort.class);
            when(facts.read(event)).thenThrow(new IllegalStateException("Unavailable")).thenReturn(ask);
            try (var context = context(source, facts);
                    var messaging = messaging(context, facts, mock(CachingConnectionFactory.class))) {
                var statistics = context.getBean(LearningStatistics.class);
                var jdbc = new JdbcTemplate(source);
                assertThat(messaging.process(message(epoch, session, event, false), SHARD))
                        .isEqualTo(DeliveryDisposition.DEFERRED);
                assertThat(jdbc.queryForObject("SELECT count(*) FROM public.event_consumer_receipt", Long.class))
                        .isZero();
                assertThat(jdbc.queryForObject("SELECT count(*) FROM public.student_question_projection", Long.class))
                        .isZero();
                assertThat(statistics.overview(now, now.plusSeconds(1)).newQuestionCount()).isZero();

                assertThat(messaging.process(message(epoch, session, event, true), SHARD))
                        .isEqualTo(DeliveryDisposition.PROCESSED);
                assertThat(jdbc.queryForObject("SELECT receipt_state FROM public.event_consumer_receipt"
                        + " WHERE event_or_task_id = ?", String.class, event)).isEqualTo("COMPLETED");
                assertThat(jdbc.queryForObject("SELECT count(*) FROM public.student_question_projection", Long.class))
                        .isOne();
                assertThat(statistics.overview(now, now.plusSeconds(1)).newQuestionCount()).isOne();

                assertThat(messaging.process(message(epoch, session, event, true), SHARD))
                        .isEqualTo(DeliveryDisposition.DUPLICATE);
                assertThat(statistics.overview(now, now.plusSeconds(1)).newQuestionCount()).isOne();
                verify(facts, times(2)).read(event);
            }
        });
    }

    private static QuestionActivityMessaging messaging(AnnotationConfigApplicationContext context,
            QuestionActivityPort facts, CachingConnectionFactory connection) {
        return new QuestionActivityMessaging(context.getBean(JpaRuntimeStateStore.class),
                context.getBean(JpaConsumerReceiptStore.class), context.getBean(SpringTransactionRunner.class),
                facts, context.getBean(QuestionActivityProjector.class), Clock.systemUTC(), connection, SHARDS,
                new QuestionActivityMessaging.Limits(1, 1));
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

    private static AnnotationConfigApplicationContext context(PGSimpleDataSource source, QuestionActivityPort facts) {
        var context = new AnnotationConfigApplicationContext();
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("question-it", Map.of(
                "spring.flyway.enabled", "false", "spring.jpa.hibernate.ddl-auto", "none")));
        context.registerBean(PGSimpleDataSource.class, () -> source);
        context.registerBean(Clock.class, Clock::systemUTC);
        context.registerBean(QuestionActivityPort.class, () -> facts);
        context.register(ConfigurationForTest.class, JpaRuntimeStateStore.class, JpaConsumerReceiptStore.class,
                SpringTransactionRunner.class, QuestionActivityProjector.class, LearningStatistics.class);
        context.refresh();
        return context;
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @EntityScan(basePackageClasses = {LearningStatistics.class, JpaRuntimeStateStore.class})
    @ComponentScan(basePackageClasses = LearningStatistics.class, useDefaultFilters = false,
            includeFilters = @ComponentScan.Filter(Repository.class))
    static class ConfigurationForTest {
    }
}
