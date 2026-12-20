package io.github.iy88.project2.notification.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.iy88.project2.core.async.message.MessageEnvelopeCodec;
import io.github.iy88.project2.core.async.outbox.OutboxPublishLauncher;
import io.github.iy88.project2.core.async.outbox.OutboxPublisher;
import io.github.iy88.project2.core.async.outbox.OutboxStore;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.postgresql.PostgresNotificationChannels;
import io.github.iy88.project2.postgresql.PostgresNotificationListener;
import io.github.iy88.project2.rabbitmq.OutboxRabbitTransport;
import io.github.iy88.project2.rabbitmq.RabbitPublisher;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;

/** Isolates the scheduler side of the inbox delivery fixture from worker startup. */
final class NotificationTestPublisher implements AutoCloseable {
    private final OutboxPublishLauncher launcher;
    private final PostgresNotificationListener listener;

    NotificationTestPublisher(DataSource source, CachingConnectionFactory connection,
            OutboxStore outbox, RuntimeStateStore runtime, Clock clock) {
        var publisher = new OutboxPublisher(outbox,
                new OutboxRabbitTransport(new RabbitPublisher(connection), Duration.ofSeconds(5)),
                new MessageEnvelopeCodec());
        launcher = new OutboxPublishLauncher(outbox, publisher, runtime, clock,
                List.of(NotificationMessaging.INBOX_ROUTE), 20);
        listener = new PostgresNotificationListener(source,
                Map.of(PostgresNotificationChannels.OUTBOX, launcher::signalChanged), launcher::recoverNow);
    }

    void start() throws InterruptedException {
        launcher.start();
        listener.start();
        assertThat(listener.awaitReady(Duration.ofSeconds(5))).as("LISTEN connection ready").isTrue();
    }

    @Override
    public void close() {
        listener.close();
        launcher.close();
    }
}
