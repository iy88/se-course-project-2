package io.github.iy88.project2.statistics.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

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
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.postgresql.ds.PGSimpleDataSource;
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
    private static final String ROUTE = "qa.question-accepted.statistics.0";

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
                "qa.question-activity", session, 1, event, "project2.event", ROUTE, 1, event.toString(), null, null);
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
