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

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.MapPropertySource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@EnabledIfSystemProperty(named = "it.dbInitEnvFile", matches = ".+")
class QuestionActivityMessagingIT {
    private static final String ROUTE = "qa.question-accepted.statistics.0";
    private static final String EXCHANGE = "project2.event";
    private static final String QUEUE = EXCHANGE + "." + ROUTE;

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
                var facts = mock(QuestionActivityPort.class);
                try (var context = context(source, facts)) {
                    startListener(context, client);
                    assertRabbitReplay(channel, epoch, facts, new JdbcTemplate(source),
                            context.getBean(LearningStatistics.class));
                }
                assertThat(channel.messageCount(QUEUE)).isZero();
                channel.queueDelete(QUEUE, true, true);
            }
        });
    }

    private static void startListener(AnnotationConfigApplicationContext context, ConnectionFactory client) {
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("question-rabbit", Map.of(
                "QA_MQ_SHARD_COUNT", 1, "RABBITMQ_HOST", client.getHost(), "RABBITMQ_PORT", client.getPort(),
                "RABBITMQ_VHOST", client.getVirtualHost(), "RABBITMQ_CONSUMER_USERNAME", client.getUsername(),
                "RABBITMQ_CONSUMER_PASSWORD", client.getPassword())));
        context.publishEvent(new ApplicationReadyEvent(new SpringApplication(ConfigurationForTest.class),
                new String[0], context, Duration.ZERO));
    }

    private static void assertRabbitReplay(Channel channel, UUID epoch, QuestionActivityPort facts, JdbcTemplate jdbc,
            LearningStatistics statistics) throws Exception {
        var now = Instant.parse("2026-10-05T11:00:00Z");
        var ask = new QuestionActivityPort.QuestionActivity(UUID.randomUUID(), UUID.randomUUID(), "STUDENT", true,
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), null, null, null, now);
        when(facts.read(ask.eventId())).thenThrow(new IllegalStateException("Retry once")).thenReturn(ask);
        assertThat(statistics.overview(now, now.plusSeconds(1)).newQuestionCount()).isZero();
        for (int delivery = 0; delivery < 2; delivery++) {
            publish(channel, message(epoch, ask.sessionId(), ask.eventId(), delivery != 0));
            awaitCommit(jdbc, ask.eventId());
            // With one consumer and prefetch=1, the next delivery proves the preceding delivery was settled.
            var marker = new QuestionActivityPort.QuestionActivity(UUID.randomUUID(), UUID.randomUUID(), "TEACHER",
                    false, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), null, null, null, now);
            when(facts.read(marker.eventId())).thenReturn(marker);
            publish(channel, message(epoch, marker.sessionId(), marker.eventId(), false));
            awaitCommit(jdbc, marker.eventId());
            assertThat(statistics.overview(now, now.plusSeconds(1)).newQuestionCount()).isOne();
        }
        verify(facts, times(2)).read(ask.eventId());
    }

    private static void publish(Channel channel, ReceivedMessage message) throws Exception {
        var properties = new AMQP.BasicProperties.Builder().messageId(message.messageId().toString())
                .contentType("application/json").deliveryMode(2).build();
        channel.basicPublish(EXCHANGE, ROUTE, true, properties, message.body());
        channel.waitForConfirmsOrDie(5000);
    }

    private static void awaitCommit(JdbcTemplate jdbc, UUID event) throws InterruptedException {
        Instant deadline = Instant.now().plusSeconds(12);
        while (Instant.now().isBefore(deadline)) {
            if (Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM public.event_consumer_receipt"
                    + " WHERE event_or_task_id = ? AND receipt_state = 'COMPLETED')", Boolean.class, event))) {
                return;
            }
            Thread.sleep(30);
        }
        throw new AssertionError("Question activity acknowledgement timed out for " + event);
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
            try (var context = context(source, facts)) {
                var messaging = context.getBean(QuestionActivityMessaging.class);
                var statistics = context.getBean(LearningStatistics.class);
                var jdbc = new JdbcTemplate(source);
                assertThat(messaging.process(message(epoch, session, event, false), ROUTE))
                        .isEqualTo(DeliveryDisposition.DEFERRED);
                assertThat(jdbc.queryForObject("SELECT count(*) FROM public.event_consumer_receipt", Long.class)).isZero();
                assertThat(statistics.overview(now, now.plusSeconds(1)).newQuestionCount()).isZero();

                assertThat(messaging.process(message(epoch, session, event, true), ROUTE))
                        .isEqualTo(DeliveryDisposition.PROCESSED);
                assertThat(jdbc.queryForObject("SELECT receipt_state FROM public.event_consumer_receipt"
                        + " WHERE event_or_task_id = ?", String.class, event)).isEqualTo("COMPLETED");
                assertThat(statistics.overview(now, now.plusSeconds(1)).newQuestionCount()).isOne();

                assertThat(messaging.process(message(epoch, session, event, true), ROUTE))
                        .isEqualTo(DeliveryDisposition.DUPLICATE);
                assertThat(statistics.overview(now, now.plusSeconds(1)).newQuestionCount()).isOne();
                verify(facts, times(2)).read(event);
            }
        });
    }

    private static ReceivedMessage message(UUID epoch, UUID session, UUID event, boolean replay) {
        var envelope = new MessageEnvelope(UUID.randomUUID(), epoch, MessageKind.EVENT, "1", "qa",
                "qa.question-activity", session, 1, event, EXCHANGE, ROUTE, 1, event.toString(), null, null);
        return new ReceivedMessage(envelope.messageId(), replay, new MessageEnvelopeCodec().encode(envelope));
    }

    private static AnnotationConfigApplicationContext context(PGSimpleDataSource source, QuestionActivityPort facts) {
        var context = new AnnotationConfigApplicationContext();
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("question-it", Map.of(
                "spring.flyway.enabled", "false", "spring.jpa.hibernate.ddl-auto", "none")));
        context.registerBean(PGSimpleDataSource.class, () -> source);
        context.registerBean(Clock.class, Clock::systemUTC);
        context.registerBean(QuestionActivityPort.class, () -> facts);
        context.register(ConfigurationForTest.class, JpaRuntimeStateStore.class, JpaConsumerReceiptStore.class,
                SpringTransactionRunner.class, QuestionActivityMessaging.class, QuestionActivityProjector.class,
                LearningStatistics.class);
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
