package io.github.iy88.project2.statistics.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import io.github.iy88.project2.core.async.consumer.ConsumerReceiptStore;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.statistics.MaterialOpenProjectionWorker;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.transaction.PlatformTransactionManager;

class StatisticsMessagingConfigurationTest {
    private final RuntimeStateStore runtime = mock(RuntimeStateStore.class);
    private final ConsumerReceiptStore receipts = mock(ConsumerReceiptStore.class);
    private final MaterialOpenProjectionWorker worker = mock(MaterialOpenProjectionWorker.class);
    private final PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
    private final Clock clock = Clock.fixed(Instant.parse("2026-12-11T04:25:00Z"), ZoneOffset.UTC);

    @Test
    void readsConsumerLimitsAndRequiresRabbitBrokerSettings() {
        var configuration = new StatisticsMessagingConfiguration();
        var environment = environment();
        try (var messaging = configuration.statisticsMessaging(runtime, receipts, transactions, worker, clock,
                environment)) {
            assertThat(messaging.limits()).isEqualTo(new StatisticsMessaging.Limits(1, 4));
        }

        var custom = environment
                .withProperty("STATISTICS_MQ_CONSUMER_CONCURRENCY", "3")
                .withProperty("STATISTICS_MQ_CONSUMER_PREFETCH", "5")
                .withProperty("STATISTICS_MQ_CONNECTION_TIMEOUT_MS", "4500");
        try (var messaging = configuration.statisticsMessaging(runtime, receipts, transactions, worker, clock,
                custom)) {
            assertThat(messaging.limits()).isEqualTo(new StatisticsMessaging.Limits(3, 5));
        }

        assertThatThrownBy(() -> configuration.statisticsMessaging(runtime, receipts, transactions, worker,
                clock, new MockEnvironment()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("RABBITMQ_HOST");
        assertThatThrownBy(() -> configuration.statisticsMessaging(runtime, receipts, transactions, worker,
                clock, environment().withProperty("STATISTICS_MQ_CONSUMER_CONCURRENCY", "0")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("STATISTICS_MQ_CONSUMER_CONCURRENCY");
        assertThatThrownBy(() -> configuration.statisticsMessaging(runtime, receipts, transactions, worker,
                clock, environment().withProperty("STATISTICS_MQ_CONSUMER_PREFETCH", "0")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("STATISTICS_MQ_CONSUMER_PREFETCH");
    }

    @Test
    void loadsTheConsumerOnlyForTheWorkerRole() {
        var runner = new ApplicationContextRunner()
                .withBean(RuntimeStateStore.class, () -> runtime)
                .withBean(ConsumerReceiptStore.class, () -> receipts)
                .withBean(PlatformTransactionManager.class, () -> transactions)
                .withBean(MaterialOpenProjectionWorker.class, () -> worker)
                .withBean(Clock.class, () -> clock)
                .withUserConfiguration(StatisticsMessagingConfiguration.class);
        runner.withPropertyValues(rabbitProperties("api"))
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean(StatisticsMessaging.class);
                });
        runner.withPropertyValues(rabbitProperties("worker"))
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(StatisticsMessaging.class);
                });
    }

    private static MockEnvironment environment() {
        return new MockEnvironment()
                .withProperty("RABBITMQ_HOST", "127.0.0.1")
                .withProperty("RABBITMQ_PORT", "5672")
                .withProperty("RABBITMQ_VHOST", "/synthetic")
                .withProperty("RABBITMQ_CONSUMER_USERNAME", "consumer")
                .withProperty("RABBITMQ_CONSUMER_PASSWORD", "consumer-secret");
    }

    private static String[] rabbitProperties(String role) {
        return new String[] {
            "APP_ROLE=" + role,
            "RABBITMQ_HOST=127.0.0.1",
            "RABBITMQ_PORT=5672",
            "RABBITMQ_VHOST=/synthetic",
            "RABBITMQ_CONSUMER_USERNAME=consumer",
            "RABBITMQ_CONSUMER_PASSWORD=consumer-secret"
        };
    }
}
