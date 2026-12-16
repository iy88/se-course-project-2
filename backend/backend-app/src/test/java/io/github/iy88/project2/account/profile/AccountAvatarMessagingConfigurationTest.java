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
    void configuresRabbitConnectionsAndRejectsMissingSettings() {
        var config = new AccountAvatarMessagingConfiguration();
        var tasks = new AccountAvatarCleanupTasks(mock(RuntimeStateStore.class), mock(OutboxStore.class));
        var cleanup = mock(AccountAvatarCleanup.class);
        var key = Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[32]);
        var settings = new SessionSettings(Clock.systemUTC(), Duration.ofDays(1), Duration.ofHours(1),
                Duration.ofMinutes(1), new EntryTokenCodec(key));
        var environment = new MockEnvironment()
                .withProperty("RABBITMQ_HOST", "127.0.0.1")
                .withProperty("RABBITMQ_PORT", "5672")
                .withProperty("RABBITMQ_VHOST", "/synthetic")
                .withProperty("RABBITMQ_PUBLISHER_USERNAME", "publisher")
                .withProperty("RABBITMQ_PUBLISHER_PASSWORD", "publisher-secret")
                .withProperty("RABBITMQ_CONSUMER_USERNAME", "consumer")
                .withProperty("RABBITMQ_CONSUMER_PASSWORD", "consumer-secret");
        try (var messaging = config.accountAvatarMessaging(tasks, cleanup, settings, environment)) {
            assertThat(messaging.publishScanIntervalMs()).isEqualTo(1_000);
        }
        assertThatThrownBy(() -> config.accountAvatarMessaging(tasks, cleanup, settings,
                new MockEnvironment().withProperty("RABBITMQ_HOST", "127.0.0.1")))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> config.accountAvatarMessaging(tasks, cleanup, settings,
                environment.withProperty("RABBITMQ_CONSUMER_USERNAME", " ")))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
