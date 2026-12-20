package io.github.iy88.project2.account.verification;

import io.github.iy88.project2.account.session.EntryTokenCodec;
import io.github.iy88.project2.account.session.SessionSettings;
import io.github.iy88.project2.core.async.outbox.OutboxStore;
import io.github.iy88.project2.smtp.MailDelivery;
import io.github.iy88.project2.smtp.SmtpDelivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.util.Base64;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import io.github.iy88.project2.account.testsupport.RuntimeTestProperties;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.transaction.PlatformTransactionManager;

class AccountVerificationRuntimeTest {
    private static final String TEST_KEY = Base64.getUrlEncoder().encodeToString(new byte[32]);

    @Test
    void registersDeliveryWithoutAnEnableFlag() {
        runtimeContext(environment(), TEST_KEY).run(context -> {
            assertThat(context).hasSingleBean(AccountVerificationMessaging.class).hasSingleBean(MailDelivery.class);
            assertThat(context.getBean(MailDelivery.class)).isInstanceOf(SmtpDelivery.class);
            assertThat(context).doesNotHaveBean(AccountVerificationCleanupJob.class);
        });
    }

    @Test
    void createsCleanupJobOnlyForTheSchedulerRole() {
        cleanupContext("scheduler").run(context -> {
            assertThat(context).hasSingleBean(AccountVerificationCleanupJob.class);
            assertThat(context).doesNotHaveBean(AccountVerificationMessaging.class);
            assertThat(context).doesNotHaveBean(MailDelivery.class);
        });
        cleanupContext("worker").run(context -> {
            assertThat(context).doesNotHaveBean(AccountVerificationCleanupJob.class);
            assertThat(context).hasSingleBean(AccountVerificationMessaging.class);
        });
        cleanupContext("api").run(context -> {
            assertThat(context).doesNotHaveBean(AccountVerificationCleanupJob.class);
            assertThat(context).doesNotHaveBean(AccountVerificationMessaging.class);
        });
    }

    @Test
    void missingRequiredDeliveryConfigurationFailsStartup() {
        runtimeContext(environment().withProperty("SMTP_HOST", ""), TEST_KEY).run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).hasRootCauseMessage("SMTP_HOST must be configured");
        });
        runtimeContext(environment(), "").run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).hasRootCauseMessage(
                    "ACCOUNT_VERIFICATION_KEY must contain 32 random bytes");
        });
    }

    @Test
    void createsSeparateRabbitConsumerAndSmtpWithoutOpeningTransport() {
        var config = new AccountVerificationDeliveryConfiguration();
        var env = environment();
        MailDelivery smtp = config.accountSmtpDelivery(env);
        var key = Base64.getUrlEncoder().encodeToString(new byte[32]);
        var settings = new SessionSettings(Clock.systemUTC(), Duration.ofDays(2), Duration.ofDays(1),
                Duration.ofMinutes(1), new EntryTokenCodec(key));
        var outbox = mock(AccountVerificationOutbox.class);
        when(outbox.store()).thenReturn(mock(OutboxStore.class));
        try (var runtime = config.accountVerificationMessaging(mock(AccountVerificationStore.class),
                new AccountVerificationCrypto(key), outbox, smtp, settings,
                mock(PlatformTransactionManager.class), config.accountVerificationRuntimeSettings(env), env)) {
            assertThat(runtime).isNotNull();
        }
    }

    @Test
    void configurationAndCipherStateRejectMissingOrMalformedInputs() {
        var config = new AccountVerificationDeliveryConfiguration();
        assertThatThrownBy(() -> config.accountSmtpDelivery(environment().withProperty("SMTP_HOST", "")))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("SMTP_HOST");
        assertThatThrownBy(() -> config.accountSmtpDelivery(
                environment().withProperty("SMTP_READ_TIMEOUT_MS", "")))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("SMTP_READ_TIMEOUT_MS");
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
        assertThatThrownBy(() -> new AccountVerificationCrypto("")).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ACCOUNT_VERIFICATION_KEY");
    }

    @Test
    void plaintextSmtpIsRejectedOutsideDevelopment() {
        var config = new AccountVerificationDeliveryConfiguration();
        var plaintext = environment().withProperty("SMTP_HOST", "127.0.0.1")
                .withProperty("SMTP_SECURITY", "PLAINTEXT");
        assertThat(config.accountSmtpDelivery(plaintext)).isInstanceOf(SmtpDelivery.class);
        assertThatThrownBy(() -> config.accountSmtpDelivery(
                plaintext.withProperty("APP_ENV", "prod")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("PLAINTEXT SMTP is only allowed in development");
    }

    private static ApplicationContextRunner runtimeContext(MockEnvironment environment, String verificationKey) {
        environment.setProperty("APP_ROLE", "worker");
        var outbox = mock(AccountVerificationOutbox.class);
        when(outbox.store()).thenReturn(mock(OutboxStore.class));
        when(outbox.openEpoch()).thenReturn(Optional.empty());
        return baseContext(environment)
                .withBean(AccountVerificationOutbox.class, () -> outbox)
                .withBean(AccountVerificationStore.class, () -> mock(AccountVerificationStore.class))
                .withBean(AccountVerificationCrypto.class, () -> new AccountVerificationCrypto(verificationKey))
                .withBean(AccountVerificationSettings.class,
                        () -> new AccountVerificationSettings(Duration.ofDays(1), Duration.ofMinutes(10), Duration.ofDays(1)))
                .withBean(PlatformTransactionManager.class, () -> mock(PlatformTransactionManager.class))
                .withBean(SessionSettings.class, () -> new SessionSettings(Clock.systemUTC(), Duration.ofDays(2),
                        Duration.ofDays(1), Duration.ofMinutes(1), new EntryTokenCodec(TEST_KEY)));
    }

    private static ApplicationContextRunner cleanupContext(String role) {
        var environment = environment();
        environment.setProperty("APP_ROLE", role);
        return baseContext(environment)
                .withBean(AccountVerificationOutbox.class, () -> mock(AccountVerificationOutbox.class))
                .withBean(AccountVerificationStore.class, () -> mock(AccountVerificationStore.class))
                .withBean(AccountVerificationCrypto.class, () -> new AccountVerificationCrypto(TEST_KEY))
                .withBean(AccountVerificationSettings.class,
                        () -> new AccountVerificationSettings(Duration.ofDays(1), Duration.ofMinutes(10), Duration.ofDays(1)))
                .withBean(PlatformTransactionManager.class, () -> mock(PlatformTransactionManager.class))
                .withBean(SessionSettings.class, () -> new SessionSettings(Clock.systemUTC(), Duration.ofDays(2),
                        Duration.ofDays(1), Duration.ofMinutes(1), new EntryTokenCodec(TEST_KEY)))
                .withBean(Clock.class, () -> Clock.systemUTC());
    }

    private static ApplicationContextRunner baseContext(MockEnvironment environment) {
        return new ApplicationContextRunner()
                .withInitializer(context -> environment.getPropertySources()
                        .forEach(context.getEnvironment().getPropertySources()::addFirst))
                .withUserConfiguration(AccountVerificationDeliveryConfiguration.class);
    }

    private static MockEnvironment environment() {
        return RuntimeTestProperties.environment().withProperty("APP_ENV", "dev")
                .withProperty("SMTP_HOST", "example.test")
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
