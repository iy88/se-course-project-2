package io.github.iy88.project2.account.profile;

import io.github.iy88.project2.account.session.EntryTokenCodec;
import io.github.iy88.project2.account.session.SessionSettings;
import io.github.iy88.project2.core.async.outbox.OutboxStore;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import java.time.Clock;
import java.time.Duration;
import java.util.Base64;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class AccountAvatarMessagingConfigurationTest {

    @Test
    void configuresRabbitConnectionsWithDefaultAvatarMessagingLimits() {
        var config = new AccountAvatarMessagingConfiguration();
        var tasks = new AccountAvatarCleanupTasks(mock(RuntimeStateStore.class), mock(OutboxStore.class));
        var cleanup = mock(AccountAvatarCleanup.class);
        var settings = settings();
        var environment = environment();
        try (var messaging = config.accountAvatarMessaging(tasks, cleanup, settings, environment)) {
            assertThat(messaging.publishScanIntervalMs()).isEqualTo(1_000);
        }
        var missingPort = limitsEnvironment().withProperty("RABBITMQ_HOST", "127.0.0.1");
        assertThatThrownBy(() -> config.accountAvatarMessaging(tasks, cleanup, settings, missingPort))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("RABBITMQ_PORT");
        assertThatThrownBy(() -> config.accountAvatarMessaging(tasks, cleanup, settings,
                environment.withProperty("RABBITMQ_CONSUMER_USERNAME", " ")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void readsCustomAvatarMessagingLimitsFromTheEnvironment() {
        var config = new AccountAvatarMessagingConfiguration();
        var tasks = new AccountAvatarCleanupTasks(mock(RuntimeStateStore.class), mock(OutboxStore.class));
        var cleanup = mock(AccountAvatarCleanup.class);
        var environment = environment()
                .withProperty("ACCOUNT_AVATAR_MQ_PUBLISH_BATCH", "25")
                .withProperty("ACCOUNT_AVATAR_MQ_CONSUMER_CONCURRENCY", "3")
                .withProperty("ACCOUNT_AVATAR_MQ_CONSUMER_PREFETCH", "5")
                .withProperty("ACCOUNT_AVATAR_MQ_PUBLISH_CONFIRM_TIMEOUT_MS", "4500")
                .withProperty("ACCOUNT_AVATAR_MQ_PUBLISH_SCAN_INTERVAL_MS", "2500");
        try (var messaging = config.accountAvatarMessaging(tasks, cleanup, settings(), environment)) {
            assertThat(messaging.publishScanIntervalMs()).isEqualTo(2_500);
        }
    }

    @Test
    void rejectsInvalidAvatarMessagingLimitsFromTheEnvironment() {
        var config = new AccountAvatarMessagingConfiguration();
        var tasks = new AccountAvatarCleanupTasks(mock(RuntimeStateStore.class), mock(OutboxStore.class));
        var cleanup = mock(AccountAvatarCleanup.class);
        assertThatThrownBy(() -> config.accountAvatarMessaging(tasks, cleanup, settings(),
                environment().withProperty("ACCOUNT_AVATAR_MQ_CONSUMER_PREFETCH", "0")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ACCOUNT_AVATAR_MQ_CONSUMER_PREFETCH");
        assertThatThrownBy(() -> config.accountAvatarMessaging(tasks, cleanup, settings(),
                environment().withProperty("ACCOUNT_AVATAR_MQ_PUBLISH_SCAN_INTERVAL_MS", "")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ACCOUNT_AVATAR_MQ_PUBLISH_SCAN_INTERVAL_MS");
    }

    private static MockEnvironment environment() {
        return limitsEnvironment()
                .withProperty("RABBITMQ_HOST", "127.0.0.1")
                .withProperty("RABBITMQ_PORT", "5672")
                .withProperty("RABBITMQ_VHOST", "/synthetic")
                .withProperty("RABBITMQ_PUBLISHER_USERNAME", "publisher")
                .withProperty("RABBITMQ_PUBLISHER_PASSWORD", "publisher-secret")
                .withProperty("RABBITMQ_CONSUMER_USERNAME", "consumer")
                .withProperty("RABBITMQ_CONSUMER_PASSWORD", "consumer-secret");
    }

    private static MockEnvironment limitsEnvironment() {
        return new MockEnvironment()
                .withProperty("ACCOUNT_AVATAR_MQ_PUBLISH_BATCH", "10")
                .withProperty("ACCOUNT_AVATAR_MQ_CONSUMER_CONCURRENCY", "1")
                .withProperty("ACCOUNT_AVATAR_MQ_CONSUMER_PREFETCH", "1")
                .withProperty("ACCOUNT_AVATAR_MQ_PUBLISH_CONFIRM_TIMEOUT_MS", "3000")
                .withProperty("ACCOUNT_AVATAR_MQ_PUBLISH_SCAN_INTERVAL_MS", "1000");
    }

    private static SessionSettings settings() {
        var key = Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[32]);
        return new SessionSettings(Clock.systemUTC(), Duration.ofDays(1), Duration.ofHours(1),
                Duration.ofMinutes(1), new EntryTokenCodec(key));
    }
}
