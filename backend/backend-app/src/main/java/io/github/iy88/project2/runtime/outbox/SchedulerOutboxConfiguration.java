package io.github.iy88.project2.runtime.outbox;

import io.github.iy88.project2.account.enrollment.PendingAdminInvitations;
import io.github.iy88.project2.core.async.outbox.OutboxRoute;
import io.github.iy88.project2.core.async.outbox.OutboxOwnership;
import io.github.iy88.project2.core.async.outbox.OutboxStore;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import javax.sql.DataSource;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/** Wires the single scheduler-role outbox publisher; api and worker roles never create it. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "APP_ROLE", havingValue = "scheduler")
class SchedulerOutboxConfiguration {
    @Bean
    SchedulerOutboxSettings schedulerOutboxSettings(Environment environment) {
        return SchedulerOutboxSettings.from(environment);
    }

    @Bean
    SchedulerOutboxRouteRegistry schedulerOutboxRouteRegistry(ObjectProvider<OutboxRoute> routeBeans,
            ObjectProvider<SchedulerOutboxRouteContributor> contributors) {
        List<OutboxRoute> additional = new ArrayList<>();
        for (OutboxRoute route : routeBeans.orderedStream().toList()) {
            additional.add(route);
        }
        for (SchedulerOutboxRouteContributor contributor : contributors.orderedStream().toList()) {
            if (contributor == null) {
                throw new IllegalArgumentException("Outbox route contributor must not be null");
            }
            Collection<OutboxRoute> contribution = contributor.routes();
            if (contribution == null) {
                throw new IllegalArgumentException("Outbox route contribution must not be null");
            }
            additional.addAll(contribution);
        }
        return SchedulerOutboxRouteRegistry.withAdditionalRoutes(additional);
    }

    @Bean(destroyMethod = "close")
    SchedulerOutboxPublisher schedulerOutboxPublisher(OutboxStore outbox, RuntimeStateStore runtime,
            SchedulerOutboxRouteRegistry routes, SchedulerOutboxSettings settings,
            DataSource dataSource, Environment environment, PendingAdminInvitations invitations,
            OutboxOwnership ownership) {
        return new SchedulerOutboxPublisher(outbox, runtime, routes, settings, dataSource,
                rabbit(environment), Clock.systemUTC(), invitations::enqueueOne, ownership);
    }

    private static CachingConnectionFactory rabbit(Environment environment) {
        var client = new com.rabbitmq.client.ConnectionFactory();
        client.setHost(required(environment, "RABBITMQ_HOST"));
        client.setPort(integer(environment, "RABBITMQ_PORT"));
        client.setVirtualHost(required(environment, "RABBITMQ_VHOST"));
        client.setUsername(required(environment, "RABBITMQ_PUBLISHER_USERNAME"));
        client.setPassword(required(environment, "RABBITMQ_PUBLISHER_PASSWORD"));
        client.setAutomaticRecoveryEnabled(false);
        client.setConnectionTimeout(3_000);
        var connection = new CachingConnectionFactory(client);
        connection.setPublisherConfirmType(CachingConnectionFactory.ConfirmType.CORRELATED);
        connection.setPublisherReturns(true);
        return connection;
    }

    private static int integer(Environment environment, String key) {
        String value = required(environment, key);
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
