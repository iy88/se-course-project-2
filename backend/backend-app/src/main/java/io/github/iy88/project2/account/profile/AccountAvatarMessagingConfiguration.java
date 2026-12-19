package io.github.iy88.project2.account.profile;

import io.github.iy88.project2.account.session.SessionSettings;

import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

@Configuration(proxyBeanMethods = false)
class AccountAvatarMessagingConfiguration {
    @Bean(destroyMethod = "close")
    AccountAvatarMessaging accountAvatarMessaging(AccountAvatarCleanupTasks tasks, AccountAvatarCleanup cleanup,
            SessionSettings settings, Environment environment) {
        var limits = AccountAvatarMessaging.Limits.from(environment);
        var publish = rabbit(environment, "RABBITMQ_PUBLISHER");
        publish.setPublisherConfirmType(CachingConnectionFactory.ConfirmType.CORRELATED);
        publish.setPublisherReturns(true);
        var consume = rabbit(environment, "RABBITMQ_CONSUMER");
        return new AccountAvatarMessaging(tasks, cleanup, publish, consume, settings.clock(), limits);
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
