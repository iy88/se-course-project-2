package io.github.iy88.project2.account.profile;

import io.github.iy88.project2.core.async.outbox.OutboxStore;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.mock.env.MockEnvironment;

class AccountAvatarMessagingConfigurationTest {

    @Test
    void configuresRabbitConsumerWithDefaultAvatarMessagingLimits() {
        var config = new AccountAvatarMessagingConfiguration();
        var tasks = new AccountAvatarCleanupTasks(mock(RuntimeStateStore.class), mock(OutboxStore.class));
        var cleanup = mock(AccountAvatarCleanup.class);
        var environment = environment();
        try (var messaging = config.accountAvatarMessaging(tasks, cleanup, environment)) {
            assertThat(messaging).isNotNull();
        }
        var missingPort = new MockEnvironment()
                .withProperty("ACCOUNT_AVATAR_MQ_CONSUMER_CONCURRENCY", "1")
                .withProperty("ACCOUNT_AVATAR_MQ_CONSUMER_PREFETCH", "1")
                .withProperty("RABBITMQ_HOST", "127.0.0.1")
                .withProperty("RABBITMQ_VHOST", "/synthetic")
                .withProperty("RABBITMQ_CONSUMER_USERNAME", "consumer")
                .withProperty("RABBITMQ_CONSUMER_PASSWORD", "consumer-secret");
        assertThatThrownBy(() -> config.accountAvatarMessaging(tasks, cleanup, missingPort))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("RABBITMQ_PORT");
        assertThatThrownBy(() -> config.accountAvatarMessaging(tasks, cleanup,
                environment.withProperty("RABBITMQ_CONSUMER_USERNAME", " ")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void readsCustomAvatarMessagingLimitsFromTheEnvironment() {
        var config = new AccountAvatarMessagingConfiguration();
        var tasks = new AccountAvatarCleanupTasks(mock(RuntimeStateStore.class), mock(OutboxStore.class));
        var cleanup = mock(AccountAvatarCleanup.class);
        var environment = environment()
                .withProperty("ACCOUNT_AVATAR_MQ_CONSUMER_CONCURRENCY", "3")
                .withProperty("ACCOUNT_AVATAR_MQ_CONSUMER_PREFETCH", "5");
        try (var messaging = config.accountAvatarMessaging(tasks, cleanup, environment)) {
            assertThat(messaging).isNotNull();
        }
    }

    @Test
    void rejectsInvalidAvatarMessagingLimitsFromTheEnvironment() {
        var config = new AccountAvatarMessagingConfiguration();
        var tasks = new AccountAvatarCleanupTasks(mock(RuntimeStateStore.class), mock(OutboxStore.class));
        var cleanup = mock(AccountAvatarCleanup.class);
        assertThatThrownBy(() -> config.accountAvatarMessaging(tasks, cleanup,
                environment().withProperty("ACCOUNT_AVATAR_MQ_CONSUMER_PREFETCH", "0")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ACCOUNT_AVATAR_MQ_CONSUMER_PREFETCH");
        assertThatThrownBy(() -> config.accountAvatarMessaging(tasks, cleanup,
                environment().withProperty("ACCOUNT_AVATAR_MQ_CONSUMER_PREFETCH", "")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ACCOUNT_AVATAR_MQ_CONSUMER_PREFETCH");
    }

    @Test
    void createsTheConsumerOnlyForTheWorkerRole() {
        var tasks = new AccountAvatarCleanupTasks(mock(RuntimeStateStore.class), mock(OutboxStore.class));
        var cleanup = mock(AccountAvatarCleanup.class);
        var environment = environment();
        var runner = new ApplicationContextRunner()
                .withInitializer(context -> environment.getPropertySources()
                        .forEach(context.getEnvironment().getPropertySources()::addFirst))
                .withUserConfiguration(AccountAvatarMessagingConfiguration.class)
                .withBean(AccountAvatarCleanupTasks.class, () -> tasks)
                .withBean(AccountAvatarCleanup.class, () -> cleanup);
        runner.withPropertyValues("APP_ROLE=worker")
                .run(context -> assertThat(context).hasSingleBean(AccountAvatarMessaging.class));
        runner.withPropertyValues("APP_ROLE=api")
                .run(context -> assertThat(context).doesNotHaveBean(AccountAvatarMessaging.class));
        runner.withPropertyValues("APP_ROLE=scheduler")
                .run(context -> assertThat(context).doesNotHaveBean(AccountAvatarMessaging.class));
    }

    private static MockEnvironment environment() {
        return new MockEnvironment()
                .withProperty("ACCOUNT_AVATAR_MQ_CONSUMER_CONCURRENCY", "1")
                .withProperty("ACCOUNT_AVATAR_MQ_CONSUMER_PREFETCH", "1")
                .withProperty("RABBITMQ_HOST", "127.0.0.1")
                .withProperty("RABBITMQ_PORT", "5672")
                .withProperty("RABBITMQ_VHOST", "/synthetic")
                .withProperty("RABBITMQ_CONSUMER_USERNAME", "consumer")
                .withProperty("RABBITMQ_CONSUMER_PASSWORD", "consumer-secret");
    }
}
