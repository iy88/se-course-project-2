package io.github.iy88.project2.search.messaging;

import io.github.iy88.project2.contracts.course.PublicationPort;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.search.index.IndexWorker;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "APP_ROLE", havingValue = "worker")
class SearchMessagingConfiguration {
    @Bean(destroyMethod = "close")
    SearchMessaging searchMessaging(PublicationPort publications, RuntimeStateStore runtime,
            IndexWorker worker, Environment environment) {
        return searchMessaging(publications, runtime, worker::wake, environment);
    }

    SearchMessaging searchMessaging(PublicationPort publications, RuntimeStateStore runtime,
            Runnable wake, Environment environment) {
        var client = new com.rabbitmq.client.ConnectionFactory();
        client.setHost(required(environment, "RABBITMQ_HOST"));
        client.setPort(Integer.parseInt(required(environment, "RABBITMQ_PORT")));
        client.setVirtualHost(required(environment, "RABBITMQ_VHOST"));
        client.setUsername(required(environment, "RABBITMQ_CONSUMER_USERNAME"));
        client.setPassword(required(environment, "RABBITMQ_CONSUMER_PASSWORD"));
        client.setAutomaticRecoveryEnabled(false);
        client.setConnectionTimeout(3000);
        return new SearchMessaging(publications, runtime, new CachingConnectionFactory(client), wake,
                environment.getProperty("SEARCH_MQ_CONSUMER_CONCURRENCY", Integer.class, 2),
                environment.getProperty("SEARCH_MQ_CONSUMER_PREFETCH", Integer.class, 8));
    }

    private static String required(Environment environment, String key) {
        String value = environment.getRequiredProperty(key);
        if (value.isBlank()) {
            throw new IllegalArgumentException(key + " must be configured");
        }
        return value;
    }
}
