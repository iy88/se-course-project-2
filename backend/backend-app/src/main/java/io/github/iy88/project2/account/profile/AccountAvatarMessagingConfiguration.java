package io.github.iy88.project2.account.profile;

import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "APP_ROLE", havingValue = "worker")
class AccountAvatarMessagingConfiguration {
    @Bean(destroyMethod = "close")
    AccountAvatarMessaging accountAvatarMessaging(AccountAvatarCleanupTasks tasks, AccountAvatarCleanup cleanup,
            Environment environment) {
        var limits = AccountAvatarMessaging.Limits.from(environment);
        return new AccountAvatarMessaging(tasks, cleanup, rabbit(environment), limits);
    }

    private static CachingConnectionFactory rabbit(Environment environment) {
        var client = new com.rabbitmq.client.ConnectionFactory();
        client.setHost(required(environment, "RABBITMQ_HOST"));
        client.setPort(Integer.parseInt(required(environment, "RABBITMQ_PORT")));
        client.setVirtualHost(required(environment, "RABBITMQ_VHOST"));
        client.setUsername(required(environment, "RABBITMQ_CONSUMER_USERNAME"));
        client.setPassword(required(environment, "RABBITMQ_CONSUMER_PASSWORD"));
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
