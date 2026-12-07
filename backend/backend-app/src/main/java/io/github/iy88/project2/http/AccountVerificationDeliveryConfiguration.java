package io.github.iy88.project2.http;

import io.github.iy88.project2.smtp.MailDelivery;
import io.github.iy88.project2.smtp.SmtpDelivery;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.transaction.PlatformTransactionManager;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "ACCOUNT_VERIFICATION_DELIVERY_ENABLED", havingValue = "true")
class AccountVerificationDeliveryConfiguration {
    @Bean
    @ConditionalOnMissingBean(MailDelivery.class)
    MailDelivery accountSmtpDelivery(Environment environment) {
        return new SmtpDelivery(required(environment, "SMTP_HOST"),
                Integer.parseInt(required(environment, "SMTP_PORT")),
                SmtpDelivery.Security.valueOf(required(environment, "SMTP_SECURITY")),
                required(environment, "SMTP_USERNAME"), required(environment, "SMTP_PASSWORD"),
                required(environment, "SMTP_FROM"));
    }

    @Bean
    ThreadPoolTaskScheduler accountVerificationScheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(3);
        scheduler.setThreadNamePrefix("account-verification-");
        return scheduler;
    }

    @Bean(destroyMethod = "close")
    AccountVerificationMessaging accountVerificationMessaging(AccountVerificationStore store,
            AccountVerificationCrypto crypto, AccountVerificationOutbox outbox, MailDelivery smtp,
            SessionSettings settings, PlatformTransactionManager manager, Environment environment) {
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
        return new AccountVerificationMessaging(outbox, store, delivery, publisher, consumer, settings.clock());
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

    private static String required(Environment environment, String key) {
        String value = environment.getRequiredProperty(key);
        if (value.isBlank()) {
            throw new IllegalArgumentException(key + " must be configured");
        }
        return value;
    }
}
