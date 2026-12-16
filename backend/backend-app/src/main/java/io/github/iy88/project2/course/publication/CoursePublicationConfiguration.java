package io.github.iy88.project2.course.publication;

import io.github.iy88.project2.core.async.outbox.OutboxStore;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.course.CoursePublicationService;
import io.github.iy88.project2.course.CourseReceiptRecovery;
import java.time.Clock;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
class CoursePublicationConfiguration {
    @Bean
    ThreadPoolTaskScheduler coursePublicationScheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(2);
        scheduler.setThreadNamePrefix("course-publication-");
        return scheduler;
    }

    @Bean
    CoursePublicationRuntimeSettings coursePublicationRuntimeSettings(Environment environment) {
        return CoursePublicationRuntimeSettings.from(environment);
    }

    @Bean(destroyMethod = "close")
    CoursePublicationMessaging coursePublicationMessaging(OutboxStore outbox, RuntimeStateStore runtime,
            CoursePublicationRuntimeSettings settings, Environment environment) {
        var publishConnection = rabbit(environment);
        publishConnection.setPublisherConfirmType(CachingConnectionFactory.ConfirmType.CORRELATED);
        publishConnection.setPublisherReturns(true);
        return new CoursePublicationMessaging(runtime, outbox, Clock.systemUTC(), publishConnection, settings);
    }

    @Bean
    CourseReceiptRecovery courseReceiptRecovery(CoursePublicationService publications,
            CoursePublicationRuntimeSettings settings) {
        return new CourseReceiptRecovery(publications, settings.receiptBatch());
    }

    private static CachingConnectionFactory rabbit(Environment environment) {
        var client = new com.rabbitmq.client.ConnectionFactory();
        client.setHost(required(environment, "RABBITMQ_HOST"));
        client.setPort(Integer.parseInt(required(environment, "RABBITMQ_PORT")));
        client.setVirtualHost(required(environment, "RABBITMQ_VHOST"));
        client.setUsername(required(environment, "RABBITMQ_PUBLISHER_USERNAME"));
        client.setPassword(required(environment, "RABBITMQ_PUBLISHER_PASSWORD"));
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
