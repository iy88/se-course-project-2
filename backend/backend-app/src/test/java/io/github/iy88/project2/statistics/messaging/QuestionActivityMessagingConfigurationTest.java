package io.github.iy88.project2.statistics.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import io.github.iy88.project2.core.async.consumer.ConsumerReceiptStore;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.rabbitmq.QueueSubscriptionSource;
import io.github.iy88.project2.statistics.QuestionActivityPort;
import io.github.iy88.project2.statistics.QuestionActivityProjector;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.NoSuchBeanDefinitionException;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.transaction.PlatformTransactionManager;

class QuestionActivityMessagingConfigurationTest {
    private final RuntimeStateStore runtime = mock(RuntimeStateStore.class);
    private final ConsumerReceiptStore receipts = mock(ConsumerReceiptStore.class);
    private final PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
    private final QuestionActivityPort facts = mock(QuestionActivityPort.class);
    private final QuestionActivityProjector projector = mock(QuestionActivityProjector.class);
    private final Clock clock = Clock.fixed(Instant.parse("2026-12-11T04:25:00Z"), ZoneOffset.UTC);

    @Test
    void readsConsumerSettingsAndRequiresRabbitBrokerConfiguration() {
        var configuration = new QuestionActivityMessagingConfiguration();
        var environment = environment();
        try (var messaging = configuration.questionActivityMessaging(runtime, receipts, transactions,
                facts, projector, clock, environment)) {
            assertThat(messaging.limits()).isEqualTo(new QuestionActivityMessaging.Limits(1, 1));
            assertThat(messaging.shardCount()).isEqualTo(1);
        }

        var custom = environment()
                .withProperty("QA_MQ_SHARD_COUNT", "3")
                .withProperty("QUESTION_ACTIVITY_MQ_CONNECTION_TIMEOUT_MS", "4500")
                .withProperty("QUESTION_ACTIVITY_MQ_CONSUMER_CONCURRENCY", "2")
                .withProperty("QUESTION_ACTIVITY_MQ_CONSUMER_PREFETCH", "5");
        try (var messaging = configuration.questionActivityMessaging(runtime, receipts, transactions,
                facts, projector, clock, custom)) {
            assertThat(messaging.limits()).isEqualTo(new QuestionActivityMessaging.Limits(2, 5));
            assertThat(messaging.shardCount()).isEqualTo(3);
        }

        assertThatThrownBy(() -> configuration.questionActivityMessaging(runtime, receipts, transactions,
                facts, projector, clock, new MockEnvironment()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("RABBITMQ_HOST");
        for (String key : List.of("RABBITMQ_HOST", "RABBITMQ_PORT", "RABBITMQ_VHOST",
                "RABBITMQ_CONSUMER_USERNAME", "RABBITMQ_CONSUMER_PASSWORD")) {
            assertThatThrownBy(() -> configuration.questionActivityMessaging(runtime, receipts, transactions,
                    facts, projector, clock, environment().withProperty(key, " ")))
                    .isInstanceOf(IllegalArgumentException.class);
        }

        for (String shards : List.of("0", "257")) {
            assertThatThrownBy(() -> configuration.questionActivityMessaging(runtime, receipts, transactions,
                    facts, projector, clock, environment().withProperty("QA_MQ_SHARD_COUNT", shards)))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("QA_MQ_SHARD_COUNT");
        }
        for (String key : List.of("QUESTION_ACTIVITY_MQ_CONNECTION_TIMEOUT_MS",
                "QUESTION_ACTIVITY_MQ_CONSUMER_CONCURRENCY", "QUESTION_ACTIVITY_MQ_CONSUMER_PREFETCH")) {
            assertThatThrownBy(() -> configuration.questionActivityMessaging(runtime, receipts, transactions,
                    facts, projector, clock, environment().withProperty(key, "")))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining(key);
            for (String value : List.of("0", "-1")) {
                assertThatThrownBy(() -> configuration.questionActivityMessaging(runtime, receipts, transactions,
                        facts, projector, clock, environment().withProperty(key, value)))
                        .isInstanceOf(IllegalArgumentException.class)
                        .hasMessageContaining(key);
            }
        }
    }

    @Test
    void registersTheConsumerOnlyForTheWorkerRole() {
        var runner = new ApplicationContextRunner()
                .withBean(RuntimeStateStore.class, () -> runtime)
                .withBean(ConsumerReceiptStore.class, () -> receipts)
                .withBean(PlatformTransactionManager.class, () -> transactions)
                .withBean(QuestionActivityPort.class, () -> facts)
                .withBean(QuestionActivityProjector.class, () -> projector)
                .withBean(Clock.class, () -> clock)
                .withUserConfiguration(QuestionActivityMessagingConfiguration.class);

        runner.withPropertyValues("APP_ROLE=api")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean(QuestionActivityMessaging.class);
                });
        runner.withPropertyValues(rabbitProperties("scheduler"))
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean(QuestionActivityMessaging.class);
                });
        runner.withPropertyValues(rabbitProperties("worker"))
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(QuestionActivityMessaging.class);
                    var messaging = context.getBean(QuestionActivityMessaging.class);
                    assertThat(context.getBean(QueueSubscriptionSource.class)).isSameAs(messaging);
                    assertThat(messaging.shardCount()).isEqualTo(1);
                    assertThat(messaging.limits()).isEqualTo(new QuestionActivityMessaging.Limits(1, 1));
                    assertThat(messaging.queueSubscriptions()).isEmpty();
                });
    }

    @Test
    void failsWorkerStartupWhenTheQuestionReaderIsAbsent() {
        new ApplicationContextRunner()
                .withBean(RuntimeStateStore.class, () -> runtime)
                .withBean(ConsumerReceiptStore.class, () -> receipts)
                .withBean(PlatformTransactionManager.class, () -> transactions)
                .withBean(QuestionActivityProjector.class, () -> projector)
                .withBean(Clock.class, () -> clock)
                .withUserConfiguration(QuestionActivityMessagingConfiguration.class)
                .withPropertyValues(rabbitProperties("worker"))
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasRootCauseInstanceOf(NoSuchBeanDefinitionException.class);
                });
    }

    @Test
    void nonWorkerRolesStartWithoutAQuestionActivityReader() {
        var runner = new ApplicationContextRunner()
                .withBean(RuntimeStateStore.class, () -> runtime)
                .withBean(ConsumerReceiptStore.class, () -> receipts)
                .withBean(PlatformTransactionManager.class, () -> transactions)
                .withBean(QuestionActivityProjector.class, () -> projector)
                .withBean(Clock.class, () -> clock)
                .withUserConfiguration(QuestionActivityMessagingConfiguration.class);

        for (String role : List.of("api", "scheduler")) {
            runner.withPropertyValues("APP_ROLE=" + role)
                    .run(context -> {
                        assertThat(context).hasNotFailed();
                        assertThat(context).doesNotHaveBean(QuestionActivityMessaging.class);
                    });
        }
    }

    @Test
    void bridgeBuildsQuestionActivityFactsFromSessionReader() {
        UUID eventId = UUID.randomUUID();
        UUID sessionId = UUID.randomUUID();
        UUID questionVersionId = UUID.randomUUID();
        Instant occurred = Instant.parse("2026-12-21T08:00:00Z");
        io.github.iy88.project2.qa.QaPorts.QuestionActivityReader reader = id ->
                id.equals(eventId)
                        ? java.util.Optional.of(new io.github.iy88.project2.qa.QaPorts.QuestionActivity(
                                eventId, UUID.randomUUID(), "STUDENT", true, sessionId, UUID.randomUUID(),
                                questionVersionId, null, null, null, occurred))
                        : java.util.Optional.empty();
        new ApplicationContextRunner()
                .withBean(io.github.iy88.project2.qa.QaPorts.QuestionActivityReader.class, () -> reader)
                .withUserConfiguration(QuestionActivityBridgeConfiguration.class)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    QuestionActivityPort port = context.getBean(QuestionActivityPort.class);
                    var fact = port.read(eventId);
                    assertThat(fact.eventId()).isEqualTo(eventId);
                    assertThat(fact.sessionId()).isEqualTo(sessionId);
                    assertThat(fact.questionVersionId()).isEqualTo(questionVersionId);
                    assertThat(fact.countsAsStudent()).isTrue();
                    assertThat(fact.occurredAt()).isEqualTo(occurred);
                    assertThat(port.read(UUID.randomUUID())).isNull();
                });
    }

    @Test
    void bridgeIsNotPublishedWithoutAReader() {
        new ApplicationContextRunner()
                .withPropertyValues("APP_ROLE=api")
                .withUserConfiguration(QuestionActivityBridgeConfiguration.class)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean(QuestionActivityPort.class);
                });
    }

    private static MockEnvironment environment() {
        return new MockEnvironment()
                .withProperty("QA_MQ_SHARD_COUNT", "1")
                .withProperty("QUESTION_ACTIVITY_MQ_CONNECTION_TIMEOUT_MS", "3000")
                .withProperty("QUESTION_ACTIVITY_MQ_CONSUMER_CONCURRENCY", "1")
                .withProperty("QUESTION_ACTIVITY_MQ_CONSUMER_PREFETCH", "1")
                .withProperty("RABBITMQ_HOST", "127.0.0.1")
                .withProperty("RABBITMQ_PORT", "5672")
                .withProperty("RABBITMQ_VHOST", "/synthetic")
                .withProperty("RABBITMQ_CONSUMER_USERNAME", "consumer")
                .withProperty("RABBITMQ_CONSUMER_PASSWORD", "consumer-secret");
    }

    private static String[] rabbitProperties(String role) {
        return new String[] {
            "APP_ROLE=" + role,
            "QA_MQ_SHARD_COUNT=1",
            "QUESTION_ACTIVITY_MQ_CONNECTION_TIMEOUT_MS=3000",
            "QUESTION_ACTIVITY_MQ_CONSUMER_CONCURRENCY=1",
            "QUESTION_ACTIVITY_MQ_CONSUMER_PREFETCH=1",
            "RABBITMQ_HOST=127.0.0.1",
            "RABBITMQ_PORT=5672",
            "RABBITMQ_VHOST=/synthetic",
            "RABBITMQ_CONSUMER_USERNAME=consumer",
            "RABBITMQ_CONSUMER_PASSWORD=consumer-secret"
        };
    }
}
