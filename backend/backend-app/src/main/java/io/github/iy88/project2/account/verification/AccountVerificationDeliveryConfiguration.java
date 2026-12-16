package io.github.iy88.project2.account.verification;

import io.github.iy88.project2.account.session.SessionSettings;
import io.github.iy88.project2.smtp.MailDelivery;
import io.github.iy88.project2.smtp.SmtpDelivery;

import java.time.Duration;
import java.util.Locale;

import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.core.env.Environment;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.transaction.PlatformTransactionManager;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
class AccountVerificationDeliveryConfiguration {
    @Bean
    MailDelivery accountSmtpDelivery(Environment environment) {
        return new SmtpDelivery(required(environment, "SMTP_HOST"),
                Integer.parseInt(required(environment, "SMTP_PORT")),
                smtpSecurity(environment),
                required(environment, "SMTP_USERNAME"), required(environment, "SMTP_PASSWORD"),
                required(environment, "SMTP_FROM"), smtpTimeouts(environment));
    }

    @Bean
    @Primary
    ThreadPoolTaskScheduler accountVerificationScheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(3);
        scheduler.setThreadNamePrefix("account-verification-");
        return scheduler;
    }

    @Bean
    AccountVerificationRuntimeSettings accountVerificationRuntimeSettings(Environment environment) {
        return AccountVerificationRuntimeSettings.from(environment);
    }

    @Bean(destroyMethod = "close")
    AccountVerificationMessaging accountVerificationMessaging(AccountVerificationStore store,
            AccountVerificationCrypto crypto, AccountVerificationOutbox outbox, MailDelivery smtp,
            SessionSettings settings, AccountVerificationSettings verification, PlatformTransactionManager manager,
            AccountVerificationRuntimeSettings runtimeSettings, Environment environment) {
        if (!crypto.configured()) {
            throw new IllegalStateException("ACCOUNT_VERIFICATION_KEY is required for verification delivery");
        }
        var publisher = rabbit(environment, "RABBITMQ_PUBLISHER");
        publisher.setPublisherConfirmType(CachingConnectionFactory.ConfirmType.CORRELATED);
        publisher.setPublisherReturns(true);
        var consumer = rabbit(environment, "RABBITMQ_CONSUMER");
        var links = AccountInvitationLinks.configured(required(environment, "ACCOUNT_TEACHER_ACTIVATION_ORIGIN"),
                required(environment, "ACCOUNT_ADMIN_ACTIVATION_ORIGIN"));
        var delivery = new AccountVerificationDelivery(store, crypto, outbox, smtp, settings.clock(), manager, links);
        return new AccountVerificationMessaging(outbox, store, delivery, publisher, consumer, settings.clock(),
                verification, runtimeSettings);
    }

    private static CachingConnectionFactory rabbit(Environment environment, String role) {
        var client = new com.rabbitmq.client.ConnectionFactory();
        client.setHost(required(environment, "RABBITMQ_HOST"));
        client.setPort(Integer.parseInt(required(environment, "RABBITMQ_PORT")));
        client.setVirtualHost(required(environment, "RABBITMQ_VHOST"));
        client.setUsername(required(environment, role + "_USERNAME"));
        client.setPassword(required(environment, role + "_PASSWORD"));
        client.setAutomaticRecoveryEnabled(false);
        client.setConnectionTimeout(3000);
        return new CachingConnectionFactory(client);
    }

    private static SmtpDelivery.Security smtpSecurity(Environment environment) {
        var security = SmtpDelivery.Security.valueOf(
                required(environment, "SMTP_SECURITY").toUpperCase(Locale.ROOT));
        if (security == SmtpDelivery.Security.PLAINTEXT
                && !"dev".equals(environment.getProperty("APP_ENV"))) {
            throw new IllegalArgumentException("PLAINTEXT SMTP is only allowed in development");
        }
        return security;
    }

    private static SmtpDelivery.Timeouts smtpTimeouts(Environment environment) {
        return new SmtpDelivery.Timeouts(
                Duration.ofMillis(integer(environment, "SMTP_CONNECTION_TIMEOUT_MS", 10_000)),
                Duration.ofMillis(integer(environment, "SMTP_READ_TIMEOUT_MS", 10_000)),
                Duration.ofMillis(integer(environment, "SMTP_WRITE_TIMEOUT_MS", 10_000)));
    }

    private static int integer(Environment environment, String key, int fallback) {
        String value = environment.getProperty(key);
        if (value == null || value.isBlank()) {
            return fallback;
        }
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException invalid) {
            throw new IllegalArgumentException(key + " must be an integer", invalid);
        }
    }

    private static String required(Environment environment, String key) {
        String value = environment.getRequiredProperty(key);
        if (value.isBlank()) {
            throw new IllegalArgumentException(key + " must be configured");
        }
        return value;
    }
}
