package io.github.iy88.project2.course.publication;

import io.github.iy88.project2.contracts.course.IndexMessageCodec;
import io.github.iy88.project2.core.async.message.MessageEnvelopeCodec;
import io.github.iy88.project2.core.async.outbox.OutboxPublisher;
import io.github.iy88.project2.core.async.outbox.OutboxRoute;
import io.github.iy88.project2.core.async.outbox.OutboxStore;
import io.github.iy88.project2.core.async.runtime.AsyncRuntimeState;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.rabbitmq.OutboxRabbitTransport;
import io.github.iy88.project2.rabbitmq.RabbitPublisher;
import java.time.Clock;
import java.util.Optional;
import java.util.UUID;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.scheduling.annotation.Scheduled;

/** Publishes only the course.search outbox route; cleanup remains on the material publisher. */
public class CoursePublicationMessaging implements AutoCloseable {
    static final OutboxRoute COURSE_SEARCH_ROUTE =
            new OutboxRoute(IndexMessageCodec.DESTINATION, IndexMessageCodec.COURSE_ROUTING_KEY);

    private final RuntimeStateStore runtime;
    private final Clock clock;
    private final CoursePublicationRuntimeSettings settings;
    private final OutboxPublisher publisher;
    private final CachingConnectionFactory publishConnection;

    public CoursePublicationMessaging(RuntimeStateStore runtime, OutboxStore outbox, Clock clock,
            CachingConnectionFactory publishConnection, CoursePublicationRuntimeSettings settings) {
        this(runtime, clock, settings, new OutboxPublisher(outbox,
                new OutboxRabbitTransport(new RabbitPublisher(publishConnection),
                        settings.publishConfirmTimeout()), new MessageEnvelopeCodec()), publishConnection);
    }

    public CoursePublicationMessaging(RuntimeStateStore runtime, Clock clock,
            CoursePublicationRuntimeSettings settings, OutboxPublisher publisher,
            CachingConnectionFactory publishConnection) {
        this.runtime = runtime;
        this.clock = clock;
        this.settings = settings;
        this.publisher = publisher;
        this.publishConnection = publishConnection;
    }

    @Scheduled(fixedDelayString = "#{@coursePublicationRuntimeSettings.publishScanIntervalMs()}",
            scheduler = "coursePublicationScheduler")
    void publishDue() {
        // Recovery for retries and notifications missed while the listener was disconnected.
        publishImmediately();
    }

    public synchronized void publishImmediately() {
        Optional<UUID> epoch = openEpoch();
        if (epoch.isEmpty()) {
            return;
        }
        try {
            publisher.publishDue(epoch.get(), COURSE_SEARCH_ROUTE, settings.publishBatch(), clock.instant());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private Optional<UUID> openEpoch() {
        return runtime.current()
                .filter(state -> state.gateState() == AsyncRuntimeState.GateState.OPEN)
                .map(AsyncRuntimeState::recoveryEpoch);
    }

    @Override
    public synchronized void close() {
        if (publishConnection != null) {
            publishConnection.destroy();
        }
    }
}
