package io.github.iy88.project2.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.core.async.OutboxStore;
import io.github.iy88.project2.smtp.MailDelivery;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.transaction.PlatformTransactionManager;

class AccountVerificationRuntimeTest {
    @Test
    void createsSeparateRabbitConnectionsAndSmtpWithoutOpeningTransport() {
        var config = new AccountVerificationDeliveryConfiguration();
        var env = environment();
        MailDelivery smtp = config.accountSmtpDelivery(env);
        var key = Base64.getUrlEncoder().encodeToString(new byte[32]);
        var settings = new SessionSettings(Clock.systemUTC(), Duration.ofDays(2), Duration.ofDays(1),
                Duration.ofMinutes(1), new EntryTokenCodec(key));
        var outbox = mock(AccountVerificationOutbox.class);
        when(outbox.store()).thenReturn(mock(OutboxStore.class));
        assertThat(config.accountVerificationScheduler().getPoolSize()).isEqualTo(3);
        try (var runtime = config.accountVerificationMessaging(mock(AccountVerificationStore.class),
                new AccountVerificationCrypto(key), outbox, smtp, settings, mock(PlatformTransactionManager.class),
                env)) {
            assertThat(runtime).isNotNull();
        }
    }

    @Test
    void configurationAndCipherStateRejectMissingOrMalformedInputs() {
        var config = new AccountVerificationDeliveryConfiguration();
        assertThatThrownBy(() -> config.accountSmtpDelivery(environment().withProperty("SMTP_HOST", "")))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("SMTP_HOST");
        assertThatThrownBy(() -> config.accountVerificationMessaging(null, new AccountVerificationCrypto(""),
                null, null, null, null, environment())).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("ACCOUNT_VERIFICATION_KEY");
        var id = java.util.UUID.randomUUID();
        var key = Base64.getUrlEncoder().encodeToString(new byte[32]);
        var crypto = new AccountVerificationCrypto(key);
        String token = crypto.issueInvitationToken();
        assertThat(token).matches("[A-Za-z0-9_-]{43}");
        assertThat(crypto.unprotect(id, crypto.protect(id, token))).isEqualTo(token);
        assertThat(crypto.invitationDigest(token)).hasSize(64).isNotEqualTo(token);
        String protectedCode = crypto.protect(id, "654321");
        assertThat(crypto.unprotect(id, protectedCode)).isEqualTo("654321");
        assertThatThrownBy(() -> crypto.unprotect(java.util.UUID.randomUUID(), protectedCode))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> crypto.unprotect(id, "AAAA")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AccountVerificationCrypto("AAAA")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AccountVerificationCrypto("").digest("test")).isInstanceOf(ApiFailure.class);
    }

    private static MockEnvironment environment() {
        return new MockEnvironment().withProperty("SMTP_HOST", "example.test")
                .withProperty("SMTP_PORT", "587").withProperty("SMTP_SECURITY", "STARTTLS")
                .withProperty("SMTP_USERNAME", "synthetic-user").withProperty("SMTP_PASSWORD", "synthetic-password")
                .withProperty("SMTP_FROM", "sender@example.test")
                .withProperty("ACCOUNT_TEACHER_ACTIVATION_ORIGIN", "https://learn.example.test")
                .withProperty("ACCOUNT_ADMIN_ACTIVATION_ORIGIN", "https://admin.example.test")
                .withProperty("RABBITMQ_HOST", "127.0.0.1").withProperty("RABBITMQ_PORT", "5672")
                .withProperty("RABBITMQ_VHOST", "/synthetic")
                .withProperty("RABBITMQ_PUBLISHER_USERNAME", "synthetic-publisher")
                .withProperty("RABBITMQ_PUBLISHER_PASSWORD", "synthetic-publisher-password")
                .withProperty("RABBITMQ_CONSUMER_USERNAME", "synthetic-consumer")
                .withProperty("RABBITMQ_CONSUMER_PASSWORD", "synthetic-consumer-password");
    }
}
